package com.tom.rv2ide.services.localmodel.assets

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 公开仓库元数据，不继承服务商密钥/头，也不执行仓库中的任何代码。 */
internal class LocalModelHub(private val open: (URI) -> HttpURLConnection = LocalModelFiles::openHttps) {
  enum class Site(val origin: String, val label: String) {
    HF("https://huggingface.co", "Hugging Face"), MS("https://modelscope.cn", "ModelScope");
  }
  data class Repo(val site: Site, val id: String, val revision: String, val parameters: Long,
      val downloads: Long, val license: String)
  data class Page(val repos: List<Repo>, val next: String?)
  data class ModelFile(val site: Site, val repo: String, val revision: String, val path: String,
      val bytes: Long, val sha256: String, val quantization: String, val parameters: Long, val license: String) {
    init {
      require(validRepo(repo) && COMMIT.matches(revision) && validFile(path))
      require(bytes in 5..(4L shl 40) && SHA.matches(sha256) && parameters in 0..10_000_000_000_000L)
      require(quantization.length in 1..100 && clean(quantization) && license.length <= 100 && clean(license))
    }
    fun downloadUri(): URI = URI(if (site == Site.HF) "${site.origin}/$repo/resolve/$revision/$path"
        else "${site.origin}/models/$repo/resolve/$revision/$path")
    fun asset(kv: Long): LocalModelAsset {
      require(kv in 1..(16L shl 20))
      val id = "community-$sha256"
      return LocalModelAsset(LocalModelTarget(id, sha256, "acs-$id", 4096),
          "${repo.substringAfter('/').removeSuffix("-GGUF")} · $quantization", parameterLabel(parameters),
          repo.substringBefore('/'), if (site == Site.HF) "${site.origin}/$repo" else "${site.origin}/models/$repo",
          bytes, kv, experimental = true, allowReadTool = false, hf = null, modelScope = null,
          quantization = quantization, license = license, community = this)
    }
    fun toJson(): JSONObject = JSONObject().put("site", site.name).put("repo", repo).put("revision", revision)
        .put("path", path).put("bytes", bytes).put("sha256", sha256).put("quantization", quantization)
        .put("parameters", parameters).put("license", license)
    companion object {
      fun fromJson(json: JSONObject) = ModelFile(Site.valueOf(json.getString("site")), json.getString("repo"),
          json.getString("revision"), json.getString("path"), json.getLong("bytes"), json.getString("sha256"),
          json.getString("quantization"), json.getLong("parameters"), json.getString("license"))
    }
  }

  fun search(site: Site, query: String, cursor: String?, token: ModelCancellationToken): Page {
    require(query.length <= 180 && clean(query) && (cursor?.length ?: 0) <= 1800)
    val url = if (site == Site.HF) {
      "${site.origin}/api/models?filter=gguf&sort=downloads&limit=50" +
          "&expand=sha&expand=downloads&expand=gated&expand=tags&expand=pipeline_tag&expand=private" +
          (if (query.isBlank()) "&pipeline_tag=text-generation" else "&search=${encode(query)}") +
          (cursor?.let { "&cursor=${encode(it)}" } ?: "")
    } else {
      val page = cursor?.toIntOrNull() ?: if (cursor == null) 1 else throw IOException("无效的社区页码。")
      require(page in 1..60)
      "${site.origin}/openapi/v1/models?filter.library=gguf&page_size=50&page_number=$page" +
          (if (query.isBlank()) "&filter.task=text-generation" else "&search=${encode(query)}")
    }
    val (body, link) = json(URI(url), token)
    return parsePage(site, body, link)
  }

  fun files(repo: Repo, token: ModelCancellationToken): List<ModelFile> {
    require(validRepo(repo.id) && (repo.revision.isEmpty() || COMMIT.matches(repo.revision)))
    if (repo.site == Site.MS) {
      val detail = JSONObject(json(URI("${repo.site.origin}/openapi/v1/models/${repo.id}"), token).first).getJSONObject("data")
      require(detail.getString("id") == repo.id && !detail.optBoolean("private") &&
          detail.opt("gated").let { it == null || it == JSONObject.NULL || it == false })
    }
    val url = if (repo.site == Site.HF) "${repo.site.origin}/api/models/${repo.id}" +
        (repo.revision.takeIf { it.isNotEmpty() }?.let { "/revision/$it" } ?: "") + "?blobs=true"
      else "${repo.site.origin}/api/v1/models/${repo.id}/repo/files?Recursive=true&Revision=" +
          (repo.revision.ifEmpty { "master" })
    return parseFiles(repo, json(URI(url), token).first)
  }

  /** 仅取有上限的 GGUF 头，读取真实 KV 结构后再允许用户确认大文件下载。 */
  fun prepare(file: ModelFile, token: ModelCancellationToken): LocalModelAsset {
    val limit = minOf(file.bytes, GgufMetadata.MAX_HEADER)
    var uri = file.downloadUri()
    repeat(6) {
      checkCancelled(token)
      require(LocalModelFiles.allowedSource(uri))
      val http = open(uri)
      val disconnect = Runnable { http.disconnect() }
      token.onCancel(disconnect)
      try {
        http.instanceFollowRedirects = false
        http.connectTimeout = 12_000; http.readTimeout = 20_000
        http.setRequestProperty("Accept-Encoding", "identity")
        http.setRequestProperty("Range", "bytes=0-${limit - 1}")
        val code = http.responseCode
        checkCancelled(token)
        if (code in listOf(301, 302, 303, 307, 308)) {
          uri = uri.resolve(http.getHeaderField("Location") ?: throw IOException("模型源缺少跳转地址。"))
        } else {
          if (code != 200 && code != 206) throw IOException("无法读取模型信息，HTTP $code。")
          if (code == 206 && (LocalModelFiles.rangeLength(http.getHeaderField("Content-Range"), 0, file.bytes)
                  ?.let { it in 1..limit } != true)) throw IOException("模型信息范围与文件身份不一致。")
          if (http.contentEncoding != null && !http.contentEncoding.equals("identity", true))
            throw IOException("模型源返回了压缩内容。")
          return http.inputStream.buffered(8192).use { file.asset(GgufMetadata.read(it) { checkCancelled(token) }.kvBytesPerToken) }
        }
      } finally { token.removeOnCancel(disconnect); http.disconnect() }
    }
    throw IOException("模型源跳转次数超限。")
  }

  private fun json(uri: URI, token: ModelCancellationToken): Pair<String, String?> {
    checkCancelled(token)
    require(uri.host in setOf("huggingface.co", "modelscope.cn") && LocalModelFiles.allowedSource(uri))
    val http = open(uri)
    val disconnect = Runnable { http.disconnect() }
    token.onCancel(disconnect)
    try {
      http.instanceFollowRedirects = false
      http.connectTimeout = 12_000; http.readTimeout = 15_000
      http.setRequestProperty("Accept", "application/json")
      http.setRequestProperty("Accept-Encoding", "identity")
      val status = http.responseCode
      checkCancelled(token)
      if (status != 200) throw IOException("无法获取社区目录，HTTP $status。")
      val out = ByteArrayOutputStream()
      http.inputStream.use { input ->
        val buf = ByteArray(8192)
        val deadline = System.nanoTime() + 30_000_000_000L
        while (true) {
          checkCancelled(token)
          if (System.nanoTime() > deadline) throw IOException("社区目录读取超时。")
          val n = input.read(buf)
          if (n < 0) break
          if (out.size() + n > 4 * 1024 * 1024) throw IOException("社区目录过大，请缩小搜索范围。")
          out.write(buf, 0, n)
        }
      }
      return out.toString("UTF-8") to http.getHeaderField("Link")
    } finally { token.removeOnCancel(disconnect); http.disconnect() }
  }

  companion object {
    private val REPO = Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")
    private val COMMIT = Regex("[a-f0-9]{40}")
    private val SHA = Regex("[a-f0-9]{64}")
    private val SIZE = Regex("(?<![A-Za-z0-9.])(\\d+(?:\\.\\d+)?)([BM])(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val EXCLUDED = Regex("mmproj|projector|adapter|lora[-_.]|(?:^|[/_.-])(?:mtp|dflash|draft|eagle\\d*|spec(?:ulative)?)(?:[/_.-]|$)|[-.]\\d{5}-of-\\d{5}|vocab|tokenizer", RegexOption.IGNORE_CASE)
    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
    private fun clean(s: String) = s.none { it.code < 32 || it.code == 127 }
    fun validRepo(repo: String) = REPO.matches(repo) && repo.split('/').none { it == "." || it == ".." }
    fun validFile(path: String): Boolean = path.length in 6..256 && path.endsWith(".gguf", true) &&
        path.split('/').all { it != "." && it != ".." && it.matches(Regex("[A-Za-z0-9_.-]+")) } && !EXCLUDED.containsMatchIn(path)
    private fun checkCancelled(token: ModelCancellationToken) { if (token.isCancelled) throw java.util.concurrent.CancellationException() }
    fun parameterLabel(n: Long): String = when {
      n <= 0 -> "?"
      n >= 1_000_000_000 -> String.format(Locale.ROOT, "%.1fB", n / 1e9)
      else -> "${n / 1_000_000}M"
    }
    private fun namedParameters(name: String): Long = SIZE.findAll(name.substringAfter('/')).mapNotNull {
      (it.groupValues[1].toDoubleOrNull()?.times(if (it.groupValues[2].equals("B", true)) 1e9 else 1e6))
          ?.takeIf { n -> n.isFinite() && n in 1.0..1e13 }?.toLong()
    }.maxOrNull() ?: 0L

    internal fun parsePage(site: Site, text: String, link: String? = null): Page {
      val data = if (site == Site.MS) JSONObject(text).getJSONObject("data") else null
      val array = data?.getJSONArray("models") ?: JSONArray(text)
      require(array.length() <= 1000)
      val repos = (0 until array.length()).mapNotNull { i ->
        val item = array.optJSONObject(i) ?: return@mapNotNull null
        val id = item.optString("id")
        if (!validRepo(id) || item.opt("gated").let { it != null && it != JSONObject.NULL && it != false } ||
            item.optBoolean("private")) return@mapNotNull null
        val task = item.optString("pipeline_tag")
        val tasks = item.optJSONArray("tasks")
        if (task.isNotEmpty() && task != "text-generation" && task != "conversational") return@mapNotNull null
        if (tasks != null && tasks.length() > 0 && (0 until tasks.length()).none {
              tasks.optString(it) in setOf("text-generation", "conversational") }) return@mapNotNull null
        val tags = item.optJSONArray("tags") ?: JSONArray()
        val license = item.optString("license").ifEmpty {
          (0 until tags.length()).map { tags.optString(it) }.firstOrNull { it.startsWith("license:") }?.removePrefix("license:").orEmpty()
        }.take(100).filter { it.code >= 32 && it.code != 127 }
        val named = namedParameters(id)
        val reported = (if (site == Site.HF) item.optJSONObject("gguf")?.optLong("total", 0) ?: 0 else item.optLong("params", 0))
            .takeIf { it in 1..10_000_000_000_000L } ?: 0
        val parameters = if (site == Site.MS && named == 0L) 0L else maxOf(named, reported)
        Repo(site, id, item.optString("sha").takeIf(COMMIT::matches).orEmpty(), parameters,
            item.optLong("downloads", 0).coerceAtLeast(0), license)
      }.distinctBy { it.id }
      val next = if (data != null) {
        val number = data.getInt("page_number")
        require(number in 1..60 && data.getInt("page_size") == 50)
        (number + 1).toString().takeIf { number < 60 && number * 50L < data.getLong("total_count") }
      } else link?.split(',')?.firstOrNull { Regex("rel=\"?next\"?").containsMatchIn(it) }?.let {
        val url = it.substringAfter('<', "").substringBefore('>')
        val uri = URI(url)
        require(uri.scheme == "https" && uri.host == "huggingface.co" && uri.path == "/api/models" && uri.userInfo == null)
        uri.rawQuery?.split('&')?.firstOrNull { q -> q.startsWith("cursor=") }?.substringAfter('=')
            ?.let { c -> URLDecoder.decode(c, "UTF-8") }?.takeIf { c -> c.length in 1..1800 && clean(c) }
      }
      return Page(repos, next)
    }

    internal fun parseFiles(repo: Repo, text: String): List<ModelFile> {
      val json = JSONObject(text)
      val revision = if (repo.site == Site.HF) {
        require(json.getString("id") == repo.id && !json.optBoolean("private"))
        require(json.opt("gated").let { it == null || it == JSONObject.NULL || it == false })
        json.getString("sha").also { require(COMMIT.matches(it) && (repo.revision.isEmpty() || it == repo.revision)) }
      } else ""
      val rows = if (repo.site == Site.HF) json.getJSONArray("siblings") else json.getJSONObject("Data").getJSONArray("Files")
      require(rows.length() <= 5000)
      return (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val path = row.optString(if (repo.site == Site.HF) "rfilename" else "Path")
        if (!validFile(path)) return@mapNotNull null
        val size = row.optLong(if (repo.site == Site.HF) "size" else "Size", 0)
        val sha = if (repo.site == Site.HF) row.optJSONObject("lfs")?.optString("sha256").orEmpty() else row.optString("Sha256")
        val rev = if (repo.site == Site.HF) revision else row.optString("Revision")
        if (size !in 5..(4L shl 40) || !SHA.matches(sha) || !COMMIT.matches(rev) ||
            (repo.revision.isNotEmpty() && repo.revision != rev)) return@mapNotNull null
        val quant = Regex("(?:^|[-_. /])((?:I?Q\\d(?:_[A-Z0-9]+)*|BF16|F16|F32))\\.gguf$", RegexOption.IGNORE_CASE)
            .find(path)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: path.substringAfterLast('/').removeSuffix(".gguf").take(100)
        ModelFile(repo.site, repo.id, rev, path, size, sha, quant, repo.parameters, repo.license)
      }.distinctBy { it.sha256 }.sortedBy { it.bytes }
    }
  }
}
