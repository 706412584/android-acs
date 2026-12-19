package com.tom.rv2ide.services.localmodel

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.services.localmodel.assets.LocalModelAsset
import com.tom.rv2ide.services.localmodel.assets.LocalModelBundle
import com.tom.rv2ide.services.localmodel.assets.LocalModelBundleFile
import com.tom.rv2ide.services.localmodel.assets.LocalModelCatalog
import com.tom.rv2ide.services.localmodel.assets.LocalModelFiles
import com.tom.rv2ide.services.localmodel.assets.LocalModelFormat
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import com.tom.rv2ide.services.localmodel.preflight.LocalModelPreflight
import com.tom.rv2ide.services.localmodel.preflight.LocalModelPreflight.Block
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelAssetsTest {
  @get:Rule val directory = TemporaryFolder()
  private val body = "GGUFfixture".toByteArray()
  private val digest = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
  private val sources = listOf(URI("https://huggingface.co/fixed"), URI("https://modelscope.cn/fixed"))
  private val asset = LocalModelAsset(LocalModelTarget("fixture", digest, "acs-fixture", 4096),
      "fixture", "0.6B", "test", "", body.size.toLong(), 114688L,
      experimental = true, allowReadTool = false, hf = sources[0], modelScope = sources[1])
  private val catalog by lazy {
    val path = "src/main/assets/localmodel/models.json"
    LocalModelCatalog.parse((File(path).takeIf { it.isFile } ?: File("core/app", path)).readText())
  }
  private val gib = 1L shl 30
  private val device = LocalModelPreflight.Device(true, 32 * gib, 28 * gib, gib, false,
      40 * gib, null, emptyList(), 4, null, LocalModelPreflight.CpuVariant.I8MM)

  @Test fun interruptedTransferUsesExactRangeAndStrongTag() {
    val first = Reply(200, body.copyOf(5), mapOf("Content-Length" to "${body.size}", "ETag" to "\"one\""))
    val second = rangeReply(5, "\"one\"")
    val files = files(first, Reply(503), second)
    assertThrows(IOException::class.java) { download(files) }
    assertEquals(body.size - 5L, files.remaining(asset))
    assertArrayEquals(body, download(files).readBytes())
    assertEquals("bytes=5-", second.sent["Range"])
    assertEquals("\"one\"", second.sent["If-Range"])
    assertFalse(File(directory.root, "$digest.part").exists())
  }

  @Test fun mismatchingRangeCanFallBackWithoutSharingValidator() {
    savePartial(5, "\"previous\"")
    val wrong = Reply(206, body.copyOfRange(4, body.size),
        mapOf("Content-Range" to "bytes 4-${body.lastIndex}/${body.size}"))
    val mirror = rangeReply(5, "\"different-source\"")
    assertArrayEquals(body, download(files(wrong, mirror)).readBytes())
    assertEquals("bytes=5-", mirror.sent["Range"])
    assertNull(mirror.sent["If-Range"])
  }

  @Test fun rangeIgnoredRestartsInsteadOfAppending() {
    savePartial(5, "\"old\"")
    val complete = Reply(200, body)
    assertArrayEquals(body, download(files(complete)).readBytes())
    assertEquals("bytes=5-", complete.sent["Range"])
  }

  @Test fun changedTagAnd416ResetBeforeRetry() {
    for (response in listOf(Reply(416), rangeReply(5, "\"changed\""))) {
      savePartial(5, "\"old\"")
      val complete = Reply(200, body)
      val files = files(response, complete)
      assertArrayEquals(body, download(files).readBytes())
      assertNull(complete.sent["Range"])
      files.delete(asset)
    }
  }

  @Test fun invalidFullContentIsNeverPromoted() {
    val wrong = body.copyOf().apply { this[lastIndex] = 0 }
    val files = files(Reply(200, wrong))
    assertThrows(IOException::class.java) { download(files) }
    assertFalse(files.installed(asset))
    assertEquals(asset.bytes, files.remaining(asset))
  }

  @Test fun repairDoesNotSilentlyRedownloadAfterDigestFailure() {
    val corrupt = body.copyOf().apply { this[lastIndex] = 0 }
    val installed = File(directory.root, "$digest.gguf").apply { writeBytes(corrupt) }
    val retry = Reply(200, body)
    val files = files(Reply(200, corrupt), retry)
    assertTrue(files.installed(asset))
    assertNull(files.verified(asset) { false })
    assertEquals(0L, files.remaining(asset))
    assertEquals(asset.bytes, files.remaining(asset, includeInstalled = false))

    assertThrows(IOException::class.java) { download(files) }
    assertArrayEquals(corrupt, installed.readBytes())
    assertFalse(File(directory.root, "$digest.part").exists())
    assertArrayEquals(body, download(files).readBytes())
    assertNull(retry.sent["Range"])
  }

  @Test fun meteredTransitionKeepsPartialWithoutSwitchingSources() {
    val first = Reply(206, body.copyOf(5), mapOf("Content-Range" to "bytes 0-4/${body.size}"))
    var allowed = true
    val files = files(first)
    assertThrows(CancellationException::class.java) {
      files.download(asset, ModelCancellationToken(), { allowed }) { _, _ -> allowed = false }
    }
    assertEquals(body.size - 5L, files.remaining(asset))
  }

  @Test fun shippedModelsUseDeviceLimitsInsteadOfCatalogGates() {
    assertEquals(setOf("0.6B", "1.7B"), catalog.filterNot { it.experimental }.map { it.parameters }.toSet())
    assertEquals(setOf("4B", "8B", "14B", "32B", "35B"), catalog.filter { it.experimental }.map { it.parameters }.toSet())
    for (model in catalog) {
      val check = LocalModelPreflight.assess(model, device, model.bytes, 0)
      assertNull(model.name, check.installBlock)
      assertNull(model.name, check.startBlock)
      assertEquals(check, LocalModelPreflight.assess(model.copy(experimental = !model.experimental), device, model.bytes, 0))
      // 是否实验性只影响提示，不再收回 file_read。
      assertTrue(model.name, model.allowReadTool)
    }
  }

  @Test fun storageAndPhysicalRamBlockInstallationEvenForResumes() {
    val model = catalog.single { it.parameters == "32B" }
    val remaining = model.bytes - 16 * gib
    fun assess(on: LocalModelPreflight.Device) = LocalModelPreflight.assess(model, on, remaining, 64L shl 20)
    val budget = assess(device)
    assertEquals(remaining + (320L shl 20), budget.requiredDisk)
    assertEquals(Block.DISK, assess(device.copy(availableDisk = budget.requiredDisk - 1)).installBlock)
    assertNull(assess(device.copy(availableDisk = budget.requiredDisk)).installBlock)
    val short = assess(device.copy(totalRam = budget.requiredRam - 1, availableRam = gib))
    assertEquals(Block.TOTAL_RAM, short.installBlock)
    assertEquals(Block.TOTAL_RAM, short.startBlock)
    assertEquals(Block.ABI, assess(device.copy(arm64 = false)).installBlock)
  }

  @Test fun temporaryMemoryPressureAllowsDownloadAndOnlyDelaysStartup() {
    val model = catalog.single { it.parameters == "4B" }
    val needed = LocalModelPreflight.assess(model, device, model.bytes, 0).requiredRam
    for (low in listOf(device.copy(availableRam = needed - 1), device.copy(lowMemory = true))) {
      val before = LocalModelPreflight.assess(model, low, model.bytes, 0)
      assertNull(before.installBlock)
      assertEquals(Block.AVAILABLE_RAM, before.startBlock)
      val installed = LocalModelPreflight.assess(model, low, 0, 0)
      assertEquals(Block.AVAILABLE_RAM, installed.startBlock)
      val released = low.copy(availableRam = needed, lowMemory = false)
      assertNull(LocalModelPreflight.assess(model, released, 0, 0).startBlock)
    }
  }

  @Test fun offsetsAndPreflightAreNotLimitedToFourGiB() {
    val size = 19_762_149_024L
    val offset = 16 * gib
    assertEquals(16L, LocalModelFiles.rangeLength("bytes $offset-${offset + 15}/$size", offset, size))
    assertNull(LocalModelFiles.rangeLength("bytes $offset-$size/$size", offset, size))
    for (bytes in listOf(9_001_752_960L, size)) {
      val large = asset.copy(bytes = bytes, kvBytesPerTokenF16 = 262144L)
      val supported = LocalModelPreflight.assess(large, device, bytes, 0)
      assertNull(supported.installBlock)
      assertNull(supported.startBlock)
      val low = LocalModelPreflight.assess(large, device.copy(availableRam = gib, availableDisk = gib), bytes, 0)
      assertEquals(Block.DISK, low.installBlock)
      assertEquals(Block.AVAILABLE_RAM, low.startBlock)
    }
    assertEquals(2, LocalModelPreflight.threadsFor(8, emptyList()))
    assertEquals(0.1..0.2, LocalModelPreflight.secondsPerToken(5.0, 10.0))
  }

  @Test fun cpuVariantFallsBackFromFeatureLine() {
    assertEquals(LocalModelPreflight.CpuVariant.GENERIC, LocalModelPreflight.classifyCpuFeatures(null))
    assertEquals(LocalModelPreflight.CpuVariant.GENERIC, LocalModelPreflight.classifyCpuFeatures("fp asimd aes"))
    assertEquals(LocalModelPreflight.CpuVariant.DOTPROD, LocalModelPreflight.classifyCpuFeatures("fp asimd asimddp asimdhp"))
    assertEquals(LocalModelPreflight.CpuVariant.I8MM, LocalModelPreflight.classifyCpuFeatures("fp asimd asimddp asimdhp i8mm"))
    assertEquals(LocalModelPreflight.CpuVariant.GENERIC, LocalModelPreflight.classifyCpuFeatures("i8mm asimddp"))
  }

  @Test fun estimateRequiresSameDeviceRuntimeAndModelProfile() {
    val chip = LocalModelPreflight.Device(true, 0, 0, 0, false, 0, "Snapdragon 855 (SKW-A0)",
        listOf(4 to 1785600L, 3 to 2419200L, 1 to 2841600L).map { (cores, peak) ->
          LocalModelPreflight.CpuCluster(cores, peak, null, null)
        }, 4, 0)
    val version = "1.1.1-1+acs1"
    val model = asset.target.copy(sha256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897")
    fun estimate(device: LocalModelPreflight.Device = chip) =
        LocalModelPreflight.estimateDecodeSeconds(model, device, version)
    assertEquals(1.0 / 7.77624..1.0 / 7.76864, estimate())
    assertNull(estimate(chip.copy(soc = "qcom")))
    assertNull(estimate(chip.copy(clusters = emptyList())))
    assertNull(estimate(chip.copy(threads = 2)))
    assertNull(estimate(chip.copy(thermal = 3)))
    assertNull(LocalModelPreflight.estimateDecodeSeconds(model.copy(contextTokens = 8192), chip, version))
    assertNull(LocalModelPreflight.estimateDecodeSeconds(model, chip, "other"))
    assertNull(LocalModelPreflight.estimateDecodeSeconds(asset.target, chip, version))
  }

  @Test fun rejectsUnlistedRedirectHostsAndCleartext() {
    assertTrue(LocalModelFiles.allowedSource(URI("https://us.aws.cdn.hf.co/model")))
    assertTrue(LocalModelFiles.allowedSource(URI("https://hf-mirror.com/owner/repo/resolve/x/base.gguf")))
    assertFalse(LocalModelFiles.allowedSource(URI("https://huggingface.co.example.org/model")))
    assertFalse(LocalModelFiles.allowedSource(URI("https://hf-mirror.com.example.org/model")))
    assertFalse(LocalModelFiles.allowedSource(URI("http://hf-mirror.com/model")))
    assertFalse(LocalModelFiles.allowedSource(URI("http://huggingface.co/model")))
    assertFalse(LocalModelFiles.allowedSource(URI("https://user@huggingface.co/model")))
  }

  @Test fun edge0CatalogIsADirectoryBundleWithPinnedFiles() {
    val model = catalog.single { it.format == LocalModelFormat.EDGE0 }
    val bundle = requireNotNull(model.bundle)
    assertEquals("35B", model.parameters)
    assertEquals("Qwen3.6-35B-A3B", model.baseModel)
    assertTrue(model.name.contains("Qwen"))
    assertEquals(21_950_688_278L, model.bytes)
    assertEquals(9, bundle.files.size)
    assertEquals(model.bytes, bundle.files.sumOf { it.bytes })
    assertEquals("base.gguf", bundle.files.last().path)
    assertEquals(32768, model.target.contextTokens)
    val base = bundle.files.last()
    assertEquals(listOf(
        "https://huggingface.co/WWRJ-2025/Edge0-35B-IRIDIS/resolve/${bundle.revision}/base.gguf",
        "https://hf-mirror.com/WWRJ-2025/Edge0-35B-IRIDIS/resolve/${bundle.revision}/base.gguf"),
        bundle.sources(base).map { it.toASCIIString() })
  }

  @Test fun edge0EightBUsesOfficialBaseAndAdapterGGUF() {
    val model = catalog.single { it.target.id == "edge0-8b-a1b-preview" }
    assertEquals(LocalModelFormat.GGUF_BUNDLE, model.format)
    assertEquals("Ling-3.0-tiny", model.baseModel)
    assertEquals(5_015_665_632L, model.bytes)
    assertEquals(32768, model.target.contextTokens)
    val bundle = requireNotNull(model.bundle)
    assertEquals("edge0-8b.gguf", bundle.baseFile)
    assertEquals("lora_edge0_8b-gguf.gguf", bundle.adapterFile)
    assertEquals(2, bundle.files.size)
    assertEquals(model.bytes, bundle.files.sumOf { it.bytes })
    val check = LocalModelPreflight.assess(model, device, model.bytes, 0)
    assertNull(check.installBlock)
    assertNull(check.startBlock)
  }

  @Test fun edge0BundleDownloadsAllFilesWithAggregateProgress() {
    val first = "first-file".toByteArray()
    val second = "secondfile".toByteArray()
    val asset = bundleAsset("first.gguf" to first, "second.gguf" to second)
    val progress = mutableListOf<Pair<Long, Long>>()
    val files = files(Reply(200, first), Reply(200, second))
    val directory = files.download(asset, ModelCancellationToken(), { true }) { sent, total ->
      progress += sent to total
    }
    assertArrayEquals(first, File(directory, "first.gguf").readBytes())
    assertArrayEquals(second, File(directory, "second.gguf").readBytes())
    assertTrue(files.installed(asset))
    assertNotNull(files.verified(asset) { false })
    assertEquals(0L, files.remaining(asset))
    assertEquals(asset.bytes, progress.last().first)
    assertEquals(asset.bytes, progress.last().second)
    files.delete(asset)
    assertFalse(files.installed(asset))
    assertFalse(directory.exists())
  }

  @Test fun edge0BundleKeepsPartialAndRejectsWrongDigest() {
    val first = "first-file".toByteArray()
    val second = "secondfile".toByteArray()
    val asset = bundleAsset("first.gguf" to first, "second.gguf" to second)
    val directory = File(directory.root, asset.target.id).apply { mkdirs() }
    File(directory, "first.gguf.part").writeBytes(first)
    assertEquals(asset.bytes - first.size, files(Reply(200, byteArrayOf())).remaining(asset))

    val wrong = second.copyOf().apply { this[lastIndex] = 0 }
    val broken = files(Reply(200, wrong))
    assertThrows(IOException::class.java) {
      broken.download(asset, ModelCancellationToken(), { true }) { _, _ -> }
    }
    assertArrayEquals(first, File(directory, "first.gguf").readBytes())
    assertFalse(File(directory, "second.gguf").exists())
    assertFalse(broken.installed(asset))
  }

  @Test fun bundleDownloadFallsBackToHuggingFaceMirror() {
    val content = "first-file".toByteArray()
    val asset = bundleAsset("first.gguf" to content)
    val attempted = mutableListOf<String>()
    val files = LocalModelFiles(directory.root) { uri ->
      attempted += uri.toASCIIString()
      if (attempted.size == 1) Blocked() else Reply(200, content)
    }
    val directory = files.download(asset, ModelCancellationToken(), { true }) { _, _ -> }
    assertArrayEquals(content, File(directory, "first.gguf").readBytes())
    assertEquals(2, attempted.size)
    assertTrue(attempted[0], attempted[0].startsWith("https://huggingface.co/"))
    assertEquals(attempted[0].replace("huggingface.co", "hf-mirror.com"), attempted[1])
  }

  @Test fun edge0PreflightRequiresI8mmAndUsesStreamingMemoryBudget() {
    val model = catalog.single { it.format == LocalModelFormat.EDGE0 }
    val generic = device.copy(cpuVariant = LocalModelPreflight.CpuVariant.GENERIC)
    assertEquals(Block.CPU, LocalModelPreflight.assess(model, generic, model.bytes, 0).installBlock)
    val check = LocalModelPreflight.assess(model, device, model.bytes, 0)
    assertNull(check.installBlock)
    assertNull(check.startBlock)
    assertEquals(6L * gib, check.requiredRam)
  }

  private fun bundleAsset(vararg entries: Pair<String, ByteArray>): LocalModelAsset {
    val bundleFiles = entries.map { (path, bytes) -> LocalModelBundleFile(path, bytes.size.toLong(), sha256(bytes)) }
    return asset.copy(
        target = LocalModelTarget("edge0-fixture", bundleFiles.last().sha256, "acs-edge0-fixture", 32768),
        bytes = bundleFiles.sumOf { it.bytes },
        format = LocalModelFormat.EDGE0,
        bundle = LocalModelBundle("owner/repo", "a".repeat(40), bundleFiles))
  }

  private fun sha256(bytes: ByteArray) =
      MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun files(vararg replies: Reply): LocalModelFiles {
    val remaining = replies.iterator()
    return LocalModelFiles(directory.root) { remaining.next() }
  }

  private fun download(files: LocalModelFiles): File =
      files.download(asset, ModelCancellationToken(), { true }) { _, _ -> }

  private fun savePartial(offset: Int, tag: String) {
    File(directory.root, "$digest.part").writeBytes(body.copyOf(offset))
    File(directory.root, "$digest.resume").writeText("1\n${body.size}\n${asset.sources().first()}\n$tag")
  }

  private fun rangeReply(offset: Int, tag: String) = Reply(206, body.copyOfRange(offset, body.size),
      mapOf("Content-Range" to "bytes $offset-${body.lastIndex}/${body.size}", "ETag" to tag))

  private open class Reply(
      private val status: Int,
      private val bytes: ByteArray = byteArrayOf(),
      private val headers: Map<String, String> = emptyMap(),
  ) : HttpURLConnection(URI("https://huggingface.co/fixed").toURL()) {
    val sent = mutableMapOf<String, String>()
    override fun getResponseCode() = status
    override fun getHeaderField(name: String?) = headers[name]
    override fun setRequestProperty(key: String, value: String) { sent[key] = value }
    override fun getInputStream() = ByteArrayInputStream(bytes)
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
  }

  /** 模拟被网络阻断的源：连接阶段直接失败。 */
  private class Blocked : Reply(200) {
    override fun getResponseCode(): Int = throw IOException("直连不可用")
  }
}
