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
    private val FILE_PATH = Regex("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*")

    private fun bundleFiles(rows: JSONArray): List<LocalModelBundleFile> {
      require(rows.length() in 1..64)
      val files = List(rows.length()) { row ->
        val entry = rows.getJSONObject(row)
        val path = entry.getString("path")
        require(path.length in 3..200 && FILE_PATH.matches(path) &&
            path.split('/').none { it == "." || it == ".." })
        val bytes = entry.getLong("bytes")
        val sha = entry.getString("sha256")
        require(bytes in 1..(4L shl 40) && sha.matches(Regex("[a-f0-9]{64}")))
        LocalModelBundleFile(path, bytes, sha)
      }
      require(files.map { it.path }.distinct().size == files.size)
      return files
    }

    internal fun parse(text: String): List<LocalModelAsset> {
      val models = JSONObject(text).getJSONArray("models")
      return List(models.length()) { index ->
        val item = models.getJSONObject(index)
        val id = item.getString("id")
        val digest = item.getString("sha256")
        val repo = item.getString("repo")
        val size = item.getLong("bytes")
        val kvBytes = item.getLong("kvBytesPerTokenF16")
        val context = item.optInt("contextTokens", 4096)
        require(id.matches(Regex("[a-z0-9][a-z0-9.-]+")) && digest.matches(Regex("[a-f0-9]{64}")))
        require(repo.matches(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+")))
        require(size > 4L && kvBytes > 0L && context in 2048..131_072)
        val format = when (val name = item.optString("format", "gguf")) {
          "gguf" -> LocalModelFormat.GGUF
          "gguf-bundle" -> LocalModelFormat.GGUF_BUNDLE
          "edge0" -> LocalModelFormat.EDGE0
          else -> throw IllegalArgumentException("未知的模型格式 $name")
        }
        val asset = when (format) {
          LocalModelFormat.GGUF -> {
            val file = item.getString("file")
            val hf = item.getString("hfRevision")
            val ms = item.getString("msRevision")
            require(file.matches(Regex("[A-Za-z0-9_.-]+\\.gguf")))
            require(hf.matches(Regex("[a-f0-9]{40}")) && ms.matches(Regex("[a-f0-9]{40}")))
            LocalModelAsset(
                LocalModelTarget(id, digest, "acs-$id", context), item.getString("name"),
                item.getString("parameters"), item.getString("publisher"), item.getString("license"),
                size, kvBytes, item.getBoolean("experimental"), item.getBoolean("allowReadTool"),
                URI("https://huggingface.co/$repo/resolve/$hf/$file"),
                URI("https://modelscope.cn/models/$repo/resolve/$ms/$file"),
                baseModel = item.optString("baseModel", ""),
            )
          }
          LocalModelFormat.GGUF_BUNDLE -> {
            val revision = item.getString("revision")
            require(revision.matches(Regex("[a-f0-9]{40}")))
            val files = bundleFiles(item.getJSONArray("files"))
            val baseFile = item.getString("baseFile")
            val adapterFile = item.getString("adapterFile")
            require(baseFile != adapterFile && baseFile.matches(Regex("[A-Za-z0-9_.-]+\\.gguf")) &&
                adapterFile.matches(Regex("[A-Za-z0-9_.-]+\\.gguf")))
            require(files.any { it.path == baseFile } && files.any { it.path == adapterFile })
            require(files.sumOf { it.bytes } == size)
            LocalModelAsset(
                LocalModelTarget(id, digest, "acs-$id", context), item.getString("name"),
                item.getString("parameters"), item.getString("publisher"), item.getString("license"),
                size, kvBytes, item.getBoolean("experimental"), item.getBoolean("allowReadTool"),
                URI("https://huggingface.co/$repo/resolve/$revision/$baseFile"), null,
                quantization = item.optString("quantization", "GGUF"),
                format = format,
                bundle = LocalModelBundle(repo, revision, files, baseFile, adapterFile),
                baseModel = item.optString("baseModel", ""),
            )
          }
          LocalModelFormat.EDGE0 -> {
            val revision = item.getString("revision")
            require(revision.matches(Regex("[a-f0-9]{40}")))
            val files = bundleFiles(item.getJSONArray("files"))
            require(files.any { it.path == "base.gguf" } && files.any { it.path == "model.json" })
            require(files.sumOf { it.bytes } == size)
            LocalModelAsset(
                LocalModelTarget(id, digest, "acs-$id", context), item.getString("name"),
                item.getString("parameters"), item.getString("publisher"), item.getString("license"),
                size, kvBytes, item.getBoolean("experimental"), item.getBoolean("allowReadTool"),
                URI("https://huggingface.co/$repo/resolve/$revision/base.gguf"), null,
                quantization = item.optString("quantization", "4-bit"),
                format = format, bundle = LocalModelBundle(repo, revision, files),
                baseModel = item.optString("baseModel", ""),
            )
          }
        }
        asset
      }.also { entries -> require(entries.map { it.target.id }.toSet().size == entries.size) }
    }
  }
}

internal enum class LocalModelFormat { GGUF, GGUF_BUNDLE, EDGE0 }

internal data class LocalModelBundleFile(val path: String, val bytes: Long, val sha256: String)

internal data class LocalModelBundle(
    val repo: String,
    val revision: String,
    val files: List<LocalModelBundleFile>,
    val baseFile: String? = null,
    val adapterFile: String? = null,
) {
  init {
    require(baseFile == null || files.any { it.path == baseFile })
    require(adapterFile == null || files.any { it.path == adapterFile })
  }

  /** 逐文件候选源：渠道决定顺序，hf-mirror 是没有代理网络下的 HF 回退。 */
  fun sources(file: LocalModelBundleFile): List<URI> {
    val hf = URI("https://huggingface.co/$repo/resolve/$revision/${file.path}")
    return orderedHuggingFace(hf)
  }
}

/** 把 huggingface.co 地址换成 hf-mirror.com 的同路径镜像；其它主机返回 null。 */
internal fun huggingFaceMirror(uri: URI): URI? =
    if (uri.host.equals("huggingface.co", ignoreCase = true))
      URI("https", null, "hf-mirror.com", -1, uri.path, uri.query, null)
    else null

/** HF 与镜像的顺序由渠道决定：CN 版镜像优先，常规版直连优先。 */
internal fun orderedHuggingFace(hf: URI): List<URI> {
  val mirror = huggingFaceMirror(hf) ?: return listOf(hf)
  return if (MirrorSources.prefersGitee()) listOf(mirror, hf) else listOf(hf, mirror)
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
    val format: LocalModelFormat = LocalModelFormat.GGUF,
    val bundle: LocalModelBundle? = null,
    val baseModel: String = "",
) {
  init {
    require((format == LocalModelFormat.GGUF) == (bundle == null))
  }

  fun sources(): List<URI> {
    // 社区模型来自用户选择的站点；HF 站点补一个无需代理的镜像回退。
    community?.let { file ->
      val origin = file.downloadUri()
      val mirror = huggingFaceMirror(origin)
      return if (mirror == null) listOf(origin)
      else if (MirrorSources.prefersGitee()) listOf(mirror, origin) else listOf(origin, mirror)
    }
    // 内置模型：顺序由渠道决定，CN 版 ModelScope 优先。
    return if (MirrorSources.prefersGitee()) listOfNotNull(modelScope, hf) else listOfNotNull(hf, modelScope)
  }
}
