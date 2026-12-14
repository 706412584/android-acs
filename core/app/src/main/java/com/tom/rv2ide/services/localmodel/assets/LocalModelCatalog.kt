package com.tom.rv2ide.services.localmodel.assets

import android.content.Context
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.json.JSONArray
import org.json.JSONObject

internal class LocalModelCatalog(
    private val record: File,
    private val bundled: List<LocalModelAsset>,
) {
  constructor(context: Context) : this(File(context.filesDir, "ai/local-models/community.json"),
      context.assets.open("localmodel/models.json").bufferedReader().use { parse(it.readText()) })

  @Volatile var damaged = false
    private set
  @Volatile private var community: List<LocalModelAsset> = loadCommunity()
  val models: List<LocalModelAsset> get() = bundled + community

  fun find(id: String): LocalModelAsset? = models.firstOrNull { it.target.id == id }

  /** 在开始下载前原子保存，暂停或进程重启后仍能找到同一文件和版本。 */
  @Synchronized
  fun register(asset: LocalModelAsset): LocalModelAsset {
    check(!damaged) { "社区安装记录损坏，未覆盖原记录。" }
    models.firstOrNull { it.target.sha256 == asset.target.sha256 }?.let {
      require(it.bytes == asset.bytes && it.kvBytesPerTokenF16 == asset.kvBytesPerTokenF16)
      return it
    }
    val source = requireNotNull(asset.community)
    require(source.asset(asset.kvBytesPerTokenF16) == asset && community.size < 512)
    saveCommunity(community + asset)
    return asset
  }

  @Synchronized
  fun forget(asset: LocalModelAsset) {
    if (asset.community == null) return
    check(!damaged) { "社区安装记录损坏，未覆盖原记录。" }
    saveCommunity(community.filterNot { it.target == asset.target })
  }

  private fun saveCommunity(next: List<LocalModelAsset>) {
    val json = JSONObject().put("version", 1).put("models", JSONArray().apply {
      next.forEach { put(requireNotNull(it.community).toJson().put("kv", it.kvBytesPerTokenF16)) }
    }).toString().toByteArray(Charsets.UTF_8)
    require(json.size <= 2 * 1024 * 1024)
    val parent = requireNotNull(record.parentFile).toPath()
    Files.createDirectories(parent)
    val temp = Files.createTempFile(parent, "community-", ".tmp")
    try {
      temp.toFile().outputStream().use { it.write(json); it.fd.sync() }
      Files.move(temp, record.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      community = next
    } finally { Files.deleteIfExists(temp) }
  }

  private fun loadCommunity(): List<LocalModelAsset> = try {
    if (Files.notExists(record.toPath(), NOFOLLOW_LINKS)) emptyList()
    else {
      require(Files.isRegularFile(record.toPath(), NOFOLLOW_LINKS) && record.length() <= 2 * 1024 * 1024)
      val json = JSONObject(record.readText())
      require(json.getInt("version") == 1)
      val array = json.getJSONArray("models")
      require(array.length() <= 512)
      List(array.length()) { i ->
        val row = array.getJSONObject(i)
        LocalModelHub.ModelFile.fromJson(row).asset(row.getLong("kv"))
      }.also { list ->
        require(list.map { it.target.id }.distinct().size == list.size)
        require(list.none { a -> bundled.any { it.target.id == a.target.id } })
      }
    }
  } catch (_: Exception) { damaged = true; emptyList() }

  companion object {
    internal fun parse(text: String): List<LocalModelAsset> {
      val models = JSONObject(text).getJSONArray("models")
      return List(models.length()) { index ->
        val item = models.getJSONObject(index)
        val id = item.getString("id")
        val digest = item.getString("sha256")
        val repo = item.getString("repo")
        val file = item.getString("file")
        val hf = item.getString("hfRevision")
        val ms = item.getString("msRevision")
        val size = item.getLong("bytes")
        val kvBytes = item.getLong("kvBytesPerTokenF16")
        require(id.matches(Regex("[a-z0-9][a-z0-9.-]+")) && digest.matches(Regex("[a-f0-9]{64}")))
        require(repo.matches(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+")) && file.matches(Regex("[A-Za-z0-9_.-]+\\.gguf")))
        require(hf.matches(Regex("[a-f0-9]{40}")) && ms.matches(Regex("[a-f0-9]{40}")))
        require(size > 4L && kvBytes > 0L)
        LocalModelAsset(
            LocalModelTarget(id, digest, "acs-$id", 4096), item.getString("name"),
            item.getString("parameters"), item.getString("publisher"), item.getString("license"),
            size, kvBytes, item.getBoolean("experimental"), item.getBoolean("allowReadTool"),
            URI("https://huggingface.co/$repo/resolve/$hf/$file"),
            URI("https://modelscope.cn/models/$repo/resolve/$ms/$file"),
        )
      }.also { entries -> require(entries.map { it.target.id }.toSet().size == entries.size) }
    }
  }
}

internal data class LocalModelAsset(
    val target: LocalModelTarget,
    val name: String,
    val parameters: String,
    val publisher: String,
    val licenseUrl: String,
    val bytes: Long,
    val kvBytesPerTokenF16: Long,
    val experimental: Boolean,
    val allowReadTool: Boolean,
    private val hf: URI?,
    private val modelScope: URI?,
    val quantization: String = "Q4_K_M",
    val license: String = "Apache-2.0",
    val community: LocalModelHub.ModelFile? = null,
) {
  fun sources(): List<URI> = community?.let { listOf(it.downloadUri()) }
      ?: if (MirrorSources.prefersGitee()) listOfNotNull(modelScope, hf) else listOfNotNull(hf, modelScope)
}
