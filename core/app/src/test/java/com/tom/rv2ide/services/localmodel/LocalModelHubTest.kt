package com.tom.rv2ide.services.localmodel

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.services.localmodel.assets.GgufMetadata
import com.tom.rv2ide.services.localmodel.assets.LocalModelCatalog
import com.tom.rv2ide.services.localmodel.assets.LocalModelHub
import com.tom.rv2ide.services.localmodel.assets.LocalModelHub.ModelFile
import com.tom.rv2ide.services.localmodel.assets.LocalModelHub.Repo
import com.tom.rv2ide.services.localmodel.assets.LocalModelHub.Site
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelHubTest {
  @get:Rule val temporary = TemporaryFolder()
  private val revision = "a".repeat(40)
  private val digest = "b".repeat(64)
  private val repo = Repo(Site.HF, "Qwen/model-1.5B-GGUF", revision, 1_500_000_000, 10, "apache-2.0")
  private val model = ModelFile(Site.HF, repo.id, revision, "quants/model-Q4_K_M.gguf", 10000,
      digest, "Q4_K_M", repo.parameters, repo.license)

  @Test fun parsesHubMetadataAndEncodedNextCursor() {
    val row = JSONObject().put("id", repo.id).put("gated", false).put("sha", revision)
        .put("downloads", 14).put("gguf", JSONObject().put("total", 1777088000))
        .put("tags", JSONArray().put("license:apache-2.0"))
    val result = LocalModelHub.parsePage(Site.HF, JSONArray().put(row).toString(),
        "<https://huggingface.co/api/models?cursor=abc%3D%2B>; rel=\"next\"")
    assertEquals("abc=+", result.next)
    assertEquals(1777088000L, result.repos.single().parameters)
    assertEquals("apache-2.0", result.repos.single().license)
  }

  @Test fun doesNotTreatGatedOrNonTextModelsAsDownloadable() {
    val rows = JSONArray()
    for (gate in listOf<Any>(true, "auto", "manual")) rows.put(JSONObject().put("id", repo.id).put("gated", gate))
    rows.put(JSONObject().put("id", repo.id).put("private", true))
    rows.put(JSONObject().put("id", repo.id).put("pipeline_tag", "text-to-speech"))
    rows.put(JSONObject().put("id", "../bad"))
    assertTrue(LocalModelHub.parsePage(Site.HF, rows.toString()).repos.isEmpty())
  }

  @Test fun nextLinkNeverSuppliesAnArbitraryHost() {
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelHub.parsePage(Site.HF, "[]", "<https://evil.example/api/models?cursor=x>; rel=\"next\"")
    }
  }

  @Test fun modelScopeUsesTotalModelSizeRatherThanSmallAuxiliaryFile() {
    val data = JSONObject().put("page_number", 1).put("page_size", 50).put("total_count", 51)
        .put("models", JSONArray().put(JSONObject().put("id", "org/model-35B-A3B-GGUF").put("params", 100000000))
            .put(JSONObject().put("id", "org/unmeasured-GGUF").put("params", 100000000)))
    val page = LocalModelHub.parsePage(Site.MS, JSONObject().put("data", data).toString())
    assertEquals(35_000_000_000, page.repos[0].parameters)
    assertEquals(0L, page.repos[1].parameters)
    assertEquals("2", page.next)
  }

  @Test fun filesArePinnedAndHaveIndependentIdentityPerQuantization() {
    val rows = JSONArray().put(hfFile("sub/model-Q4_K_M.gguf", digest, 10000))
        .put(hfFile("sub/model-Q8_0.gguf", "c".repeat(64), 20000))
    val files = LocalModelHub.parseFiles(repo, hfFiles(rows))
    assertEquals(listOf("Q4_K_M", "Q8_0"), files.map { it.quantization })
    assertTrue(files[0].downloadUri().toString().contains("/resolve/$revision/sub/"))
    assertNotEquals(files[0].asset(28672).target, files[1].asset(28672).target)
    assertTrue(files[0].asset(28672).allowReadTool)
    assertTrue(files[0].asset(28672).experimental)
    val hf = files[0].downloadUri()
    assertEquals(listOf(hf, URI("https://hf-mirror.com${hf.path}")), files[0].asset(28672).sources())
  }

  @Test fun rejectsTraversalSplitsAndAuxiliaryFiles() {
    val paths = listOf("../model.gguf", "/model.gguf", "sub//model.gguf", "sub/%2e%2e/model.gguf",
        "mmproj-model.gguf", "model-00001-of-00002.gguf", "model-dflash.gguf", "model-mtp-q8_0.gguf",
        "model.gguf?x=y", "model.gguf#x", "evil\\model.gguf")
    for (path in paths) assertFalse(path, LocalModelHub.validFile(path))
    val rows = JSONArray().put(hfFile("model.gguf", "bad", 10000)).put(hfFile("model-Q4_K_M.gguf", digest, -1))
    assertTrue(LocalModelHub.parseFiles(repo, hfFiles(rows)).isEmpty())
    assertThrows(IllegalArgumentException::class.java) { model.copy(path = "../x.gguf") }
    assertThrows(IllegalArgumentException::class.java) { model.copy(revision = "main") }
  }

  @Test fun changedRevisionAndGatedRepoAreRejectedAtFileLookup() {
    val rows = JSONArray().put(hfFile("model.gguf", digest, 10000))
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelHub.parseFiles(repo, JSONObject(hfFiles(rows)).put("sha", "c".repeat(40)).toString())
    }
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelHub.parseFiles(repo, JSONObject(hfFiles(rows)).put("gated", "manual").toString())
    }
  }

  @Test fun modelScopeUsesItsOwnRevisionAndDigestNotInferredHfMirror() {
    val ms = repo.copy(site = Site.MS, revision = "")
    val data = JSONObject().put("Data", JSONObject().put("Files", JSONArray()
        .put(JSONObject().put("Path", model.path).put("Size", model.bytes).put("Revision", revision).put("Sha256", digest))))
    val file = LocalModelHub.parseFiles(ms, data.toString()).single()
    assertEquals("https://modelscope.cn/models/${repo.id}/resolve/$revision/${model.path}", file.downloadUri().toString())
    assertEquals(listOf(file.downloadUri()), file.asset(28672).sources())
  }

  @Test fun cataloguePersistsBeforeDownloadAndSurvivesRestart() {
    val record = File(temporary.root, "models/community.json")
    val catalogue = LocalModelCatalog(record, emptyList())
    val asset = model.asset(28672)
    assertEquals(asset, catalogue.register(asset))
    assertEquals(asset, LocalModelCatalog(record, emptyList()).find(asset.target.id))
    assertEquals(asset, catalogue.register(asset))
    assertEquals(1, catalogue.models.size)
    assertFalse(record.readText().contains("apiKey"))
  }

  @Test fun sameDigestReusesBundledIdentityAndTamperedAssetIsRejected() {
    val file = File(temporary.root, "community.json")
    val asset = model.asset(28672)
    val bundled = asset.copy(target = asset.target.copy(id = "built-in", alias = "acs-built-in"), community = null)
    val catalogue = LocalModelCatalog(file, listOf(bundled))
    assertEquals(bundled, catalogue.register(asset))
    assertFalse(file.exists())
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelCatalog(file, emptyList()).register(asset.copy(allowReadTool = false))
    }
  }

  @Test fun invalidRecordIsPreservedAndCannotBeSilentlyOverwritten() {
    val file = File(temporary.root, "community.json").apply { writeText("{") }
    val catalogue = LocalModelCatalog(file, emptyList())
    assertTrue(catalogue.damaged)
    assertThrows(IllegalStateException::class.java) { catalogue.register(model.asset(28672)) }
    assertEquals("{", file.readText())
  }

  @Test fun failedRecordWriteDoesNotChangeCatalogue() {
    val parent = File(temporary.root, "not-a-directory").apply { writeText("keep") }
    val catalogue = LocalModelCatalog(File(parent, "community.json"), emptyList())
    assertThrows(Exception::class.java) { catalogue.register(model.asset(28672)) }
    assertTrue(catalogue.models.isEmpty())
    assertEquals("keep", parent.readText())
  }

  @Test fun parsesRealAttentionDimensionsInsteadOfParameterBasedRamGuess() {
    val info = GgufMetadata.read(ByteArrayInputStream(header()))
    assertEquals("qwen2", info.architecture)
    assertEquals(28672L, info.kvBytesPerToken)
  }

  @Test fun rejectsMalformedOversizedAndSplitGguf() {
    assertThrows(IOException::class.java) { GgufMetadata.read(ByteArrayInputStream(byteArrayOf(1, 2, 3))) }
    assertThrows(IOException::class.java) { GgufMetadata.read(ByteArrayInputStream(header(heads = 0))) }
    assertThrows(IOException::class.java) { GgufMetadata.read(ByteArrayInputStream(header(split = 2))) }
    val bad = ByteArrayOutputStream().apply {
      le(0x46554747, 4); le(3, 4); le(1, 8); le(1, 8); le(Long.MAX_VALUE, 8)
    }.toByteArray()
    assertThrows(IOException::class.java) { GgufMetadata.read(ByteArrayInputStream(bad)) }
  }

  @Test fun metadataInspectionUsesExactByteRangeAndCanBeCancelled() {
    val body = header()
    val reply = Reply(206, body, mapOf("Content-Range" to "bytes 0-${body.lastIndex}/${body.size}"))
    val candidate = model.copy(bytes = body.size.toLong())
    val asset = LocalModelHub { reply }.prepare(candidate, ModelCancellationToken())
    assertEquals("bytes=0-${body.lastIndex}", reply.sent["Range"])
    assertEquals(28672L, asset.kvBytesPerTokenF16)
    assertFalse(reply.instanceFollowRedirects)
    val token = ModelCancellationToken().also { it.cancel() }
    assertThrows(CancellationException::class.java) { LocalModelHub { error("not contacted") }.prepare(candidate, token) }
  }

  @Test fun metadataRejectsRangeMismatchAndUnsafeRedirectBeforeContact() {
    val mismatch = Reply(206, header(), mapOf("Content-Range" to "bytes 1-10/10000"))
    assertThrows(IOException::class.java) { LocalModelHub { mismatch }.prepare(model, ModelCancellationToken()) }
    var calls = 0
    val redirect = Reply(302, byteArrayOf(), mapOf("Location" to "https://evil.example/model.gguf"))
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelHub { calls++; redirect }.prepare(model, ModelCancellationToken())
    }
    assertEquals(1, calls)
  }

  @Test fun removingCommunityEntryDoesNotLeaveAnUndeletableCard() {
    val file = File(temporary.root, "community.json")
    val catalogue = LocalModelCatalog(file, emptyList())
    val asset = model.asset(28672)
    catalogue.register(asset)
    catalogue.forget(asset)
    assertTrue(catalogue.models.isEmpty())
    assertTrue(LocalModelCatalog(file, emptyList()).models.isEmpty())
    assertEquals(asset, catalogue.register(asset))
  }

  @Test fun tokenizerLargerThanEightMiBDoesNotPreventInspectingTheModel() {
    val prefix = header().apply { this[16] = 8 }
    val out = ByteArrayOutputStream().apply {
      write(prefix); text("tokenizer.large"); le(8, 4)
      val size = 9 * 1024 * 1024
      le(size.toLong(), 8); write(ByteArray(size))
    }
    assertEquals(28672L, GgufMetadata.read(ByteArrayInputStream(out.toByteArray())).kvBytesPerToken)
    val exceeding = ByteArrayOutputStream().apply {
      write(prefix); text("tokenizer.large"); le(8, 4); le(GgufMetadata.MAX_HEADER + 1, 8)
    }
    assertThrows(IOException::class.java) { GgufMetadata.read(ByteArrayInputStream(exceeding.toByteArray())) }
  }

  @Test fun perLayerHeadsAndSlidingWindowWidthsUseTheirOwnDimensions() {
    val fields = linkedMapOf("block_count" to longArrayOf(2), "embedding_length" to longArrayOf(1536),
        "attention.head_count" to longArrayOf(12, 12), "attention.head_count_kv" to longArrayOf(2, 4),
        "attention.key_length" to longArrayOf(128), "attention.value_length" to longArrayOf(128),
        "attention.key_length_swa" to longArrayOf(64), "attention.value_length_swa" to longArrayOf(64),
        "attention.sliding_window_pattern" to longArrayOf(1, 0))
    assertEquals(2560L, GgufMetadata.read(ByteArrayInputStream(architectureHeader("gemma4", fields))).kvBytesPerToken)
    fields["attention.shared_kv_layers"] = longArrayOf(1)
    assertEquals(512L, GgufMetadata.read(ByteArrayInputStream(architectureHeader("gemma4", fields))).kvBytesPerToken)
  }

  @Test fun mlaMatchesCurrentRuntimeWithoutDuplicatingTheCompressedCache() {
    val fields = linkedMapOf("block_count" to longArrayOf(27), "embedding_length" to longArrayOf(2048),
        "attention.head_count" to longArrayOf(16), "attention.head_count_kv" to longArrayOf(1),
        "attention.key_length" to longArrayOf(576), "attention.value_length" to longArrayOf(512),
        "attention.key_length_mla" to longArrayOf(192), "attention.value_length_mla" to longArrayOf(128))
    assertEquals(31104L, GgufMetadata.read(ByteArrayInputStream(architectureHeader("deepseek2", fields))).kvBytesPerToken)
  }

  @Test fun maliciousMetadataCannotExpandSmallIntegerArraysIntoUnboundedHeap() {
    val bytes = ByteArrayOutputStream().apply {
      le(0x46554747, 4); le(3, 4); le(1, 8); le(18, 8)
      text("general.architecture"); le(8, 4); text("qwen2")
      repeat(17) {
        text("x$it.block_count"); le(9, 4); le(0, 4); le(4096, 8); write(ByteArray(4096))
      }
    }.toByteArray()
    assertEquals("GGUF 维度内存预算超限。", assertThrows(IOException::class.java) {
      GgufMetadata.read(ByteArrayInputStream(bytes))
    }.message)
  }

  @Test fun malformedMetadataCannotRetainUnlimitedDimensionKeys() {
    val bytes = ByteArrayOutputStream().apply {
      le(0x46554747, 4); le(3, 4); le(1, 8); le(66, 8)
      text("general.architecture"); le(8, 4); text("qwen2")
      repeat(65) { text("x$it.block_count"); le(0, 4); le(1, 1) }
    }.toByteArray()
    assertEquals("GGUF 维度字段过多。", assertThrows(IOException::class.java) {
      GgufMetadata.read(ByteArrayInputStream(bytes))
    }.message)
  }

  private fun architectureHeader(architecture: String, fields: Map<String, LongArray>): ByteArray = ByteArrayOutputStream().apply {
    le(0x46554747, 4); le(3, 4); le(1, 8); le(fields.size + 1L, 8)
    text("general.architecture"); le(8, 4); text(architecture)
    for ((name, values) in fields) {
      text("$architecture.$name")
      if (values.size == 1) { le(4, 4); le(values[0], 4) }
      else { le(9, 4); le(4, 4); le(values.size.toLong(), 8); values.forEach { le(it, 4) } }
    }
  }.toByteArray()

  private fun hfFile(path: String, sha: String, size: Long) = JSONObject().put("rfilename", path)
      .put("size", size).put("lfs", JSONObject().put("sha256", sha))
  private fun hfFiles(rows: JSONArray) = JSONObject().put("id", repo.id).put("sha", revision)
      .put("gated", false).put("siblings", rows).toString()
  private fun ByteArrayOutputStream.le(n: Long, size: Int) { repeat(size) { write((n ushr (it * 8)).toInt() and 255) } }
  private fun ByteArrayOutputStream.text(s: String) { val b = s.toByteArray(); le(b.size.toLong(), 8); write(b) }
  private fun header(heads: Long = 12, split: Long = 1): ByteArray = ByteArrayOutputStream().apply {
    le(0x46554747, 4); le(3, 4); le(1, 8); le(7, 8)
    text("general.architecture"); le(8, 4); text("qwen2")
    for ((name, n) in listOf("qwen2.block_count" to 28L, "qwen2.embedding_length" to 1536L,
        "qwen2.attention.head_count" to heads, "qwen2.attention.head_count_kv" to 2L, "split.count" to split)) {
      text(name); le(4, 4); le(n, 4)
    }
    text("tokenizer.test"); le(9, 4); le(8, 4); le(2, 8); text("one"); text("two")
  }.toByteArray()
  private class Reply(private val code: Int, private val body: ByteArray, private val headers: Map<String, String>) :
      HttpURLConnection(URI("https://huggingface.co/fixed").toURL()) {
    val sent = mutableMapOf<String, String>()
    override fun getResponseCode() = code
    override fun getHeaderField(name: String?) = headers[name]
    override fun setRequestProperty(key: String, value: String) { sent[key] = value }
    override fun getInputStream() = ByteArrayInputStream(body)
    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
  }
}
