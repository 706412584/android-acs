package com.tom.rv2ide.services.localmodel.runtime

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.services.localmodel.assets.LocalModelFormat
import com.tom.rv2ide.services.localmodel.contract.LocalModelEndpoint
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** 单个工作线程拥有子进程；不根据端口、PID 文件或进程名认领其它进程。 */
internal class LocalModelRuntime(
    private val directory: File,
    private val parentPid: Int,
    private val launch: (ProcessBuilder) -> Process = ProcessBuilder::start,
    private val open: (String) -> HttpURLConnection = {
      URL(LocalModelEndpoint.ORIGIN + it).openConnection(Proxy.NO_PROXY) as HttpURLConnection
    },
    private val checkPort: () -> Unit = ::checkPortAvailable,
    private val createKeyFile: (File) -> File = { folder ->
      Files.createTempFile(folder.toPath(), "key-", ".txt",
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))).toFile()
    },
) {
  class Session(val target: LocalModelRunTarget, val key: String, val threads: Int, private val process: Process) {
    fun isAlive(): Boolean = process.isAlive
    fun waitForExit(ms: Long): Boolean = process.waitFor(ms, TimeUnit.MILLISECONDS)
  }

  data class DecodeSample(val tokens: Int, val millis: Double) {
    val secondsPerToken: Double get() = millis / tokens / 1000.0
  }

  @Volatile private var owned: Process? = null

  fun hasLiveChild(): Boolean = owned?.isAlive == true

  fun start(
      executable: File, model: File, target: LocalModelRunTarget, options: LocalModelLaunchOptions,
      cancellation: ModelCancellationToken, format: LocalModelFormat = LocalModelFormat.GGUF,
      lora: File? = null,
  ): Session {
    val cancelled = cancellation::isCancelled
    if (cancelled()) throw CancellationException()
    stop()
    checkPort()
    if (!directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建内置模型运行目录。")
    // 异常退出后只清本功能上一代的临时凭据，独立于模型和终端文件。
    Files.newDirectoryStream(directory.toPath(), "key-*.txt").use { entries ->
      for (entry in entries) Files.deleteIfExists(entry)
    }
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    val keyPath = createKeyFile(directory).toPath()
    try {
      keyPath.toFile().writeText("$key\n")
      val command = if (format == LocalModelFormat.EDGE0)
        options.edge0Argv(executable, model, target.model, keyPath.toFile())
      else options.argv(executable, model, target.model, keyPath.toFile(), lora)
      val builder = ProcessBuilder(command)
          .directory(directory).redirectErrorStream(true)
      builder.environment().apply {
        clear()
        put("ACS_LLAMA_PARENT_PID", parentPid.toString())
        put("HOME", directory.absolutePath)
        put("TMPDIR", directory.absolutePath)
        put("PREFIX", executable.parentFile!!.parentFile!!.absolutePath)
        put("PATH", "/system/bin")
        put("LC_ALL", "C")
      }
      if (cancelled()) throw CancellationException()
      val process = launch(builder).also { owned = it }
      process.outputStream.close()
      val stopDuringStartup = Runnable { runCatching { process.destroy() } }
      cancellation.onCancel(stopDuringStartup)
      try {
        return awaitReady(process, key, keyPath, target, options.decodeThreads, cancellation, format)
      } finally {
        cancellation.removeOnCancel(stopDuringStartup)
      }
    } catch (error: Exception) {
      runCatching(::stop)
      throw error
    } finally {
      Files.deleteIfExists(keyPath)
    }
  }

  private fun awaitReady(process: Process, key: String, keyPath: java.nio.file.Path,
      target: LocalModelRunTarget, threads: Int, cancellation: ModelCancellationToken,
      format: LocalModelFormat): Session {
    val bound = AtomicBoolean(false)
    val bindFailed = AtomicBoolean(false)
    // 只提取本子进程的绑定信号，不保存 stdout。
    Thread({
      runCatching {
        process.inputStream.bufferedReader().useLines { lines ->
          lines.forEach { line ->
            if (if (format == LocalModelFormat.EDGE0) {
                  line.contains("Listening: ${LocalModelEndpoint.ORIGIN} model=")
                } else line.endsWith(": listening on ${LocalModelEndpoint.ORIGIN}")) bound.set(true)
            if (line.contains("couldn't bind HTTP server socket")) bindFailed.set(true)
          }
        }
      }
    }, "acs-llama-output").apply { isDaemon = true; start() }

    // Edge0 首次加载 21.9GB 资产并预热比 llama 运行时慢。
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(if (format == LocalModelFormat.EDGE0) 300 else 120)
    fun checkStarting() {
      if (cancellation.isCancelled) throw CancellationException()
      if (bindFailed.get()) throw IOException("本地模型端口已被占用，未接管现有服务。")
      if (!process.isAlive) throw IOException("模型运行时提前结束（退出码 ${process.exitValue()}）。")
      if (System.nanoTime() >= deadline) throw IOException("等待内置模型就绪超时。")
    }
    fun probe(path: String, key: String?, body: String?, limitMs: Long): Reply? {
      checkStarting()
      val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceIn(1, limitMs)
      return request(path, key, body, remaining.toInt(), cancellation).also { checkStarting() }
    }
    while (!bound.get()) {
      checkStarting()
      process.waitFor(100, TimeUnit.MILLISECONDS)
    }
    // 绑定成功时 llama-server 已读取 key-file；服务运行期间不再保留凭据文件。
    Files.deleteIfExists(keyPath)
    while (true) {
      // Edge0 在配置了 API key 后连回环健康检查也要鉴权（本仓库打的补丁）。
      val health = probe("/health", key.takeIf { format == LocalModelFormat.EDGE0 }, null, 1_000)
      if (health?.status == 200 && JSONObject(health.body).optString("status") == "ok") break
      if (health != null && health.status != 503) throw IOException("内置模型健康检查失败。")
      process.waitFor(250, TimeUnit.MILLISECONDS)
    }

    val listing = probe("/v1/models", key, null, 2_000)
    val models = listing?.takeIf { it.status == 200 }?.let { JSONObject(it.body).optJSONArray("data") }
        ?: throw IOException("内置模型未返回模型清单。")
    if ((0 until models.length()).none { models.optJSONObject(it)?.optString("id") == target.model.alias }) {
      throw IOException("本地运行时返回了不匹配的模型。")
    }
    val chat = chatBody(target, "Say OK.", 12).toString()
    if (probe("/v1/chat/completions", null, "{}", 2_000)?.status != 401) {
      throw IOException("内置模型未通过回环鉴权检查。")
    }
    // Edge0 没有 llama.cpp 的 OpenAI 预算端点；上下文长度由服务端在请求时校验。
    if (format != LocalModelFormat.EDGE0) {
      val counted = probe("/v1/chat/completions/input_tokens", key, chat, 2_000)
      val inputTokens = counted?.takeIf { it.status == 200 }?.let { JSONObject(it.body).optInt("input_tokens") } ?: 0
      if (inputTokens !in 1..(target.model.contextTokens - 12)) {
        throw IOException("内置模型未通过输入长度检查。")
      }
    }
    val smoke = probe("/v1/chat/completions", key, chat, 90_000)
    val reply = smoke?.takeIf { it.status == 200 }?.let { JSONObject(it.body).optJSONArray("choices") }
        ?.optJSONObject(0)?.optJSONObject("message")?.opt("content") as? String
    if (reply.isNullOrBlank()) throw IOException("内置模型未通过首次生成检查。")
    return Session(target, key, threads, process)
  }

  /** 固定测试提示，不读取项目或会话；只使用服务端的解码计数和时长。 */
  fun measure(config: ModelConfig, target: LocalModelRunTarget, cancellation: ModelCancellationToken): DecodeSample? {
    if (!config.isManagedLocalReady) return null
    val body = chatBody(target, "List the integers from 1 to 100 in order, separated by commas.", MEASUREMENT_TOKENS)
        .put("cache_prompt", false).toString()
    val reply = request("/v1/chat/completions", config.apiKey, body, 45_000, cancellation)
    if (!config.isManagedLocalReady || reply?.status != 200) return null
    val timings = JSONObject(reply.body).optJSONObject("timings") ?: return null
    val tokens = timings.opt("predicted_n") as? Int ?: return null
    val millis = (timings.opt("predicted_ms") as? Number)?.toDouble() ?: return null
    return if (tokens in 2..MEASUREMENT_TOKENS && millis.isFinite() && millis > 0)
      DecodeSample(tokens, millis) else null
  }

  private fun chatBody(target: LocalModelRunTarget, prompt: String, maxTokens: Int): JSONObject =
      JSONObject().put("model", target.model.alias).put("max_tokens", maxTokens).put("temperature", 0)
          .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

  fun stop() {
    val process = owned ?: return
    if (process.isAlive) {
      process.destroy()
      if (!process.waitFor(3, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        if (!process.waitFor(2, TimeUnit.SECONDS)) throw IOException("模型进程尚未退出，未启动其它进程。")
      }
    }
    owned = null
  }

  private data class Reply(val status: Int, val body: String)

  private fun request(path: String, key: String?, body: String?, timeoutMs: Int,
      cancellation: ModelCancellationToken): Reply? {
    val http = open(path)
    val disconnect = Runnable { runCatching { http.disconnect() } }
    try {
      cancellation.onCancel(disconnect)
      if (cancellation.isCancelled) throw CancellationException()
      http.connectTimeout = minOf(2_000, timeoutMs)
      http.readTimeout = timeoutMs
      http.instanceFollowRedirects = false
      http.useCaches = false
      http.setRequestProperty("Connection", "close")
      if (key != null) http.setRequestProperty("Authorization", "Bearer $key")
      if (body != null) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        http.requestMethod = "POST"
        http.doOutput = true
        http.setRequestProperty("Content-Type", "application/json")
        http.setFixedLengthStreamingMode(bytes.size)
        http.outputStream.use { it.write(bytes) }
      }
      val status = http.responseCode
      if (status != 200) return Reply(status, "")
      val result = http.inputStream.bufferedReader().use { reader ->
        val buffer = CharArray(4096)
        val text = StringBuilder()
        while (true) {
          val n = reader.read(buffer)
          if (n < 0) break
          if (text.length + n > 64 * 1024) throw IOException("回环探测响应过长。")
          text.append(buffer, 0, n)
        }
        text.toString()
      }
      return Reply(status, result)
    } catch (_: IOException) {
      return null
    } finally {
      cancellation.removeOnCancel(disconnect)
      http.disconnect()
    }
  }

  companion object {
    private const val MEASUREMENT_TOKENS = 96

    private fun checkPortAvailable() {
      try {
        ServerSocket().use {
          it.reuseAddress = true
          it.bind(InetSocketAddress(LocalModelEndpoint.HOST, LocalModelEndpoint.PORT))
        }
      } catch (_: BindException) {
        throw IOException("本地模型端口已被占用，未接管现有服务。")
      }
    }
  }
}
