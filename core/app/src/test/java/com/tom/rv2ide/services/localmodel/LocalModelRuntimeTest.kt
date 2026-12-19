package com.tom.rv2ide.services.localmodel

import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.ai.protocol.ModelConfig
import com.tom.rv2ide.services.localmodel.assets.LocalModelFormat
import com.tom.rv2ide.services.localmodel.contract.LocalModelRunTarget
import com.tom.rv2ide.services.localmodel.contract.LocalModelTarget
import com.tom.rv2ide.services.localmodel.install.LocalModelApt
import com.tom.rv2ide.services.localmodel.runtime.LocalModelLaunchOptions
import com.tom.rv2ide.services.localmodel.runtime.LocalModelRuntime
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelRuntimeTest {
  @get:Rule val temporary = TemporaryFolder()
  private val target = LocalModelRunTarget(LocalModelTarget("fixture", "digest", "acs-fixture", 4096), "first")
  private val listening = "srv  server_on_li: listening on http://127.0.0.1:38080\n"

  @Test fun compatibleCpuProfileKeepsSingleSlotAndDefaultPrefixReuse() {
    val argv = launchArgs(LocalModelLaunchOptions(4))
    fun option(name: String): String {
      assertEquals(name, 1, argv.count { it == name })
      return argv[argv.indexOf(name) + 1]
    }
    assertEquals("none", option("--device"))
    assertEquals("0", option("--gpu-layers"))
    assertEquals("1", option("--parallel"))
    assertEquals("0", option("--cache-ram"))
    assertEquals("f16", option("--cache-type-k"))
    assertEquals("f16", option("--cache-type-v"))
    assertEquals("auto", option("--flash-attn"))
    assertTrue("--no-repack" in argv)
    assertFalse(argv.any { it == "--repack" || it == "--load-mode" || it.startsWith("--spec-") ||
        it == "--cache-prompt" || it == "--no-cache-prompt" })
  }

  @Test fun experimentalProfilesCannotLaunchWithTheCompatibleRuntime() {
    val cpu = LocalModelLaunchOptions(4)
    for (options in listOf(
        cpu.copy(repack = true),
        cpu.copy(loading = LocalModelLaunchOptions.Loading.READ),
        cpu.copy(keyCache = LocalModelLaunchOptions.Cache.Q8_0, valueCache = LocalModelLaunchOptions.Cache.Q8_0),
        cpu.copy(speculation = LocalModelLaunchOptions.Speculation.NGRAM),
        cpu.copy(speculation = LocalModelLaunchOptions.Speculation.DRAFT))) {
      assertThrows(IllegalArgumentException::class.java) { launchArgs(options) }
    }
  }

  @Test fun openClProfileOnlyOffloadsLayersAndRejectsOtherBackends() {
    val cpu = launchArgs(LocalModelLaunchOptions(4))
    val gpu = launchArgs(LocalModelLaunchOptions(4, backend = LocalModelLaunchOptions.Backend.OPENCL))
    val expected = cpu.toMutableList().also {
      it[it.indexOf("--device") + 1] = "GPUOpenCL"
      it[it.indexOf("--gpu-layers") + 1] = "99"
    }
    assertEquals(expected, gpu)
    for (backend in listOf(LocalModelLaunchOptions.Backend.VULKAN, LocalModelLaunchOptions.Backend.HEXAGON)) {
      assertThrows(IllegalArgumentException::class.java) { launchArgs(LocalModelLaunchOptions(4, backend = backend)) }
    }
    assertThrows(IllegalArgumentException::class.java) {
      launchArgs(LocalModelLaunchOptions(4, backend = LocalModelLaunchOptions.Backend.OPENCL, repack = true))
    }
  }

  private fun launchArgs(options: LocalModelLaunchOptions) = options.argv(
      File(temporary.root, "bin/llama-server"), File(temporary.root, "model.gguf"),
      target.model, File(temporary.root, "key.txt"))

  @Test fun requiresOwnBindHealthAliasAuthAndGeneration() {
    val process = Child(listening)
    val requests = mutableListOf<String>()
    val modelList = Reply(200, """{"data":[{"id":"acs-fixture"}]}""")
    val count = Reply(200, """{"input_tokens":18}""")
    val generation = Reply(200, """{"choices":[{"message":{"content":"OK"}}]}""")
    val replies = listOf(Reply(503), Reply(200, """{"status":"ok"}"""), modelList,
        Reply(401), count, generation).iterator()
    var keyOnDisk = ""
    val runtime = runtime(launch = { builder ->
      val argv = builder.command()
      val key = File(argv[argv.indexOf("--api-key-file") + 1])
      keyOnDisk = key.readText().trim()
      assertTrue(keyOnDisk.matches(Regex("[0-9a-f]{64}")))
      assertFalse(argv.any { it.contains(keyOnDisk) })
      assertEquals("42", builder.environment()["ACS_LLAMA_PARENT_PID"])
      assertNull(builder.environment()["LD_PRELOAD"])
      process
    }, open = { path -> requests.add(path); replies.next() })
    val session = start(runtime)
    assertEquals(target, session.target)
    assertEquals(2, session.threads)
    assertEquals(keyOnDisk, session.key)
    assertEquals(listOf("/health", "/health", "/v1/models", "/v1/chat/completions",
        "/v1/chat/completions/input_tokens", "/v1/chat/completions"), requests)
    assertEquals("Bearer $keyOnDisk", modelList.headers["Authorization"])
    assertEquals("Bearer $keyOnDisk", count.headers["Authorization"])
    assertEquals("Bearer $keyOnDisk", generation.headers["Authorization"])
    assertFalse(generation.instanceFollowRedirects)
    assertTrue(File(temporary.root, "run").listFiles().orEmpty().isEmpty())
    runtime.stop()
    assertFalse(session.isAlive())
    runtime.stop()
    assertEquals(1, process.stops)
  }

  @Test fun missingInputCountStopsBeforeGeneration() {
    val child = Child(listening)
    val replies = listOf(Reply(200, """{"status":"ok"}"""),
        Reply(200, """{"data":[{"id":"acs-fixture"}]}"""), Reply(401), Reply(200, "{}")).iterator()
    val runtime = runtime({ child }, { replies.next() })
    assertThrows(IOException::class.java) { start(runtime) }
    assertFalse(replies.hasNext())
    assertFalse(child.isAlive)
  }

  @Test fun measuresOnlyDecodeTimeWithAnAuthorizedFixedPrompt() {
    val reply = Reply(200, """{"timings":{"prompt_ms":5000,"predicted_n":24,"predicted_ms":3000.0}}""")
    val runtime = runtime({ error("测速不另起进程") }, { path ->
      assertEquals("/v1/chat/completions", path)
      reply
    })
    val sample = checkNotNull(runtime.measure(config(), target, ModelCancellationToken()))
    assertEquals(0.125, sample.secondsPerToken, 0.000001)
    assertEquals("Bearer fixture-key", reply.headers["Authorization"])
    assertFalse(reply.instanceFollowRedirects)
    val request = org.json.JSONObject(reply.sent.toString("UTF-8"))
    assertEquals(target.model.alias, request.getString("model"))
    assertEquals(96, request.getInt("max_tokens"))
    assertFalse(request.getBoolean("cache_prompt"))
    val messages = request.getJSONArray("messages")
    assertEquals(1, messages.length())
    assertEquals("List the integers from 1 to 100 in order, separated by commas.",
        messages.getJSONObject(0).getString("content"))
  }

  @Test fun rejectsMissingOrInvalidDecodeTimings() {
    for (body in listOf("{}", """{"timings":{"predicted_ms":10}}""",
        """{"timings":{"predicted_n":1,"predicted_ms":1}}""",
        """{"timings":{"predicted_n":97,"predicted_ms":1}}""",
        """{"timings":{"predicted_n":2.5,"predicted_ms":5}}""",
        """{"timings":{"predicted_n":3,"predicted_ms":0}}""",
        """{"timings":{"predicted_n":3,"predicted_ms":"NaN"}}""")) {
      val runtime = runtime({ error("测速不另起进程") }, { Reply(200, body) })
      assertNull(body, runtime.measure(config(), target, ModelCancellationToken()))
    }
  }

  @Test fun expiredMeasurementLeaseCannotSendOrReturnASample() {
    var ready = false
    val config = config { ready }
    var sent = 0
    val runtime = runtime({ error("测速不另起进程") }, {
      sent++
      object : Reply(200, """{"timings":{"predicted_n":10,"predicted_ms":1000}}""") {
        override fun getResponseCode(): Int {
          ready = false
          return super.getResponseCode()
        }
      }
    })
    assertNull(runtime.measure(config, target, ModelCancellationToken()))
    assertEquals(0, sent)
    ready = true
    assertNull(runtime.measure(config, target, ModelCancellationToken()))
    assertEquals(1, sent)
  }

  private fun config(ready: () -> Boolean = { true }) = ModelConfig.managedLocal(
      "localllm", "fixture", "fixture", "fixture-key", target.model.alias, target.model.contextTokens, false, ready)

  @Test fun differentAliasAbortsAndCleansOwnChild() {
    val process = Child(listening)
    val replies = listOf(Reply(200, """{"status":"ok"}"""),
        Reply(200, """{"data":[{"id":"other"}]}""")).iterator()
    val runtime = runtime({ process }, { replies.next() })
    assertThrows(IOException::class.java) { start(runtime) }
    assertFalse(process.isAlive)
    assertTrue(File(temporary.root, "run").listFiles().orEmpty().isEmpty())
  }

  @Test fun occupiedPortNeverStartsOrProbes() {
    val runtime = runtime({ error("端口冲突时不能启动") }, { error("端口冲突时不能请求") }) {
      throw IOException("端口占用")
    }
    assertThrows(IOException::class.java) { start(runtime) }
  }

  @Test fun exitAndCancellationBeforeBindNeverProbe() {
    for (exitEarly in listOf(true, false)) {
      val child = Child("")
      val token = ModelCancellationToken()
      val runtime = runtime({
        if (exitEarly) child.destroy() else token.cancel()
        child
      }, { error("未经归属核验不能请求") })
      if (exitEarly) assertThrows(IOException::class.java) { start(runtime, token) }
      else assertThrows(CancellationException::class.java) { start(runtime, token) }
      assertFalse(child.isAlive)
    }
  }

  @Test fun cancellationDuringProbeDisconnectsAndDoesNotPublishReady() {
    val child = Child(listening)
    val token = ModelCancellationToken()
    val probe = object : Reply(200, """{"status":"ok"}""") {
      override fun getResponseCode(): Int {
        token.cancel()
        assertTrue(disconnected)
        assertFalse(child.isAlive)
        return super.getResponseCode()
      }
    }
    val runtime = runtime({ child }, { path ->
      assertEquals("/health", path)
      probe
    })
    assertThrows(CancellationException::class.java) { start(runtime, token) }
    assertEquals(1, child.stops)
  }

  @Test fun llamaBundleAddsLoraAdapterArgument() {
    val lora = File(temporary.root, "lora.gguf")
    val argv = LocalModelLaunchOptions(2).argv(
        File(temporary.root, "bin/llama-server"), File(temporary.root, "base.gguf"),
        target.model, File(temporary.root, "key.txt"), lora)
    assertEquals("--lora", argv[argv.indexOf("--lora")])
    assertEquals(lora.absolutePath, argv[argv.indexOf("--lora") + 1])
  }

  @Test fun edge0LaunchUsesServeArgumentsAndCpuOnly() {
    val argv = LocalModelLaunchOptions(4).edge0Argv(
        File(temporary.root, "runtime/edge0-infer"), File(temporary.root, "edge0-35b"),
        target.model, File(temporary.root, "key.txt"))
    assertEquals("serve", argv[1])
    assertEquals("cpu", argv[argv.indexOf("--device") + 1])
    assertEquals("4096", argv[argv.indexOf("--context") + 1])
    assertEquals("off", argv[argv.indexOf("--thinking") + 1])
    assertEquals("acs-fixture", argv[argv.indexOf("--alias") + 1])
    assertThrows(IllegalArgumentException::class.java) {
      LocalModelLaunchOptions(4, backend = LocalModelLaunchOptions.Backend.OPENCL)
          .edge0Argv(File(temporary.root, "edge0-infer"), File(temporary.root, "model"),
              target.model, File(temporary.root, "key.txt"))
    }
  }

  @Test fun edge0ReadinessUsesItsListeningLineAndSkipsInputTokenBudget() {
    val process = Child("Listening: http://127.0.0.1:38080 model=acs-fixture\n")
    val requests = mutableListOf<String>()
    val modelList = Reply(200, """{"data":[{"id":"acs-fixture"}]}""")
    val generation = Reply(200, """{"choices":[{"message":{"content":"OK"}}]}""")
    val replies = listOf(Reply(200, """{"status":"ok"}"""), modelList, Reply(401), generation).iterator()
    val runtime = runtime(launch = { builder ->
      assertEquals("serve", builder.command()[1])
      process
    }, open = { path -> requests.add(path); replies.next() })
    val session = runtime.start(File(temporary.root, "runtime/edge0-infer"), File(temporary.root, "edge0-35b"),
        LocalModelRunTarget(target.model.copy(contextTokens = 32768), "first"),
        LocalModelLaunchOptions(2), ModelCancellationToken(), LocalModelFormat.EDGE0)
    assertEquals(listOf("/health", "/v1/models", "/v1/chat/completions", "/v1/chat/completions"), requests)
    assertEquals("Bearer ${session.key}", modelList.headers["Authorization"])
    runtime.stop()
  }

  @Test fun runtimePackageMustDeclareNoRelations() {
    // 与 WSL 上 dpkg-deb 1.23.7 的实测输出一致：没有关系字段时输出为空，有则逐行给出。
    assertEquals(listOf("Pre-Depends", "Depends", "Conflicts", "Breaks", "Replaces", "Provides"),
        LocalModelApt.RELATION_FIELDS)
    assertTrue(LocalModelApt.declaresNoRelations(""))
    assertTrue(LocalModelApt.declaresNoRelations("\n"))
    assertFalse(LocalModelApt.declaresNoRelations("Depends: libc++\nBreaks: y\n"))
    assertFalse(LocalModelApt.declaresNoRelations("Conflicts: acs-llama-server-old"))
    assertFalse(LocalModelApt.declaresNoRelations("Provides: llama-server"))
  }

  @Test fun prefixMatchesByFileIdentityNotPathString() {
    val prefix = temporary.newFolder("files", "usr")
    assertTrue(LocalModelApt.isExpectedPrefix(prefix, prefix))
    // 路径字符串不同但是同一目录：对应 /data/user/0 被 bind mount 到 /data 的情形。
    assertTrue(LocalModelApt.isExpectedPrefix(File(prefix.parentFile, "./usr"), prefix))
    assertFalse(LocalModelApt.isExpectedPrefix(temporary.newFolder("other"), prefix))
    assertFalse(LocalModelApt.isExpectedPrefix(File(temporary.root, "missing"), prefix))
    assertFalse(LocalModelApt.isExpectedPrefix(prefix, File(temporary.root, "missing")))
  }

  @Test fun prefixMatchesThroughSymbolicLink() {
    val prefix = temporary.newFolder("real", "usr")
    val link = File(temporary.root, "link")
    val created = runCatching { java.nio.file.Files.createSymbolicLink(link.toPath(), prefix.toPath()) }.isSuccess
    org.junit.Assume.assumeTrue("symbolic links unavailable on this host", created)
    assertTrue(LocalModelApt.isExpectedPrefix(link, prefix))
    assertFalse(LocalModelApt.isExpectedPrefix(link, temporary.newFolder("elsewhere")))
  }

  private fun runtime(launch: (ProcessBuilder) -> Process, open: (String) -> HttpURLConnection,
      checkPort: () -> Unit = {}): LocalModelRuntime = LocalModelRuntime(File(temporary.root, "run"),
      42, launch, open, checkPort, { File.createTempFile("key-", ".txt", it) })

  private fun start(runtime: LocalModelRuntime, token: ModelCancellationToken = ModelCancellationToken()) =
      runtime.start(File(temporary.root, "bin/llama-server"), File(temporary.root, "model.gguf"),
          target, LocalModelLaunchOptions(2), token)

  private class Child(private val output: String) : Process() {
    @Volatile private var alive = true
    var stops = 0
    override fun getOutputStream() = ByteArrayOutputStream()
    override fun getInputStream() = ByteArrayInputStream(output.toByteArray())
    override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
    override fun isAlive() = alive
    override fun waitFor() = exitValue()
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
      if (alive) Thread.yield()
      return !alive
    }
    override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 1
    override fun destroy() {
      if (alive) { alive = false; stops++ }
    }
  }

  private open class Reply(private val status: Int, private val body: String = "") :
      HttpURLConnection(URI("http://127.0.0.1:38080").toURL()) {
    val headers = mutableMapOf<String, String>()
    var disconnected = false
      private set
    override fun setRequestProperty(key: String, value: String) { headers[key] = value }
    override fun getResponseCode() = status
    override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
    val sent = ByteArrayOutputStream()
    override fun getOutputStream() = sent
    override fun disconnect() { disconnected = true }
    override fun connect() = Unit
    override fun usingProxy() = false
  }
}
