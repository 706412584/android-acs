package com.tom.rv2ide.services.localmodel.install

import android.content.Context
import com.tom.rv2ide.ai.protocol.AppProxy
import com.tom.rv2ide.services.localmodel.contract.localModelSha256
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import org.json.JSONObject

internal class LocalModelApt(context: Context, private val directory: File) {
  private val app = context.applicationContext
  private val prefix: File get() = Environment.PREFIX
  private val statusFile: File get() = File(prefix, "var/lib/dpkg/status")
  private val executable: File get() = File(prefix, "bin/llama-server")
  private val manifest by lazy {
    app.assets.open("localmodel/runtime.json").bufferedReader().use { reader ->
      val data = JSONObject(reader.readText())
      Manifest(data.getString("version"), data.getLong("bytes"), data.getString("sha256"),
          data.getString("executableSha256")).also {
        check(data.getString("package") == PACKAGE && data.getString("architecture") == ARCH &&
            data.getString("file") == it.filename)
      }
    }
  }

  val downloadBytes: Long get() = manifest.bytes
  val version: String get() = manifest.version
  fun hasRuntimeCandidate(): Boolean = executable.isFile && executable.canExecute()

  enum class PrefixState { READY, EMPTY, DAMAGED }

  fun prefixState(): PrefixState {
    if (!isExpectedPrefix(prefix, File(EXPECTED_PREFIX))) return PrefixState.DAMAGED
    if (statusFile.isFile && listOf("apt-get", "dpkg", "dpkg-query", "dpkg-deb").all {
          File(prefix, "bin/$it").canExecute()
        }) return PrefixState.READY
    val staging = File(prefix.parentFile, "usr-staging")
    return if (Files.notExists(staging.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
        cleanBootstrapDirectory(prefix)) PrefixState.EMPTY else PrefixState.DAMAGED
  }

  /** 读取版本声明不能替代对即将执行的文件做校验。 */
  fun verifiedExecutable(cancelled: () -> Boolean): File? {
    if (prefixState() != PrefixState.READY || !executable.canExecute() ||
        Files.isSymbolicLink(executable.toPath())) return null
    val query = execute("dpkg-query", listOf("-W", "-f=\${Status}\\n\${Version}\\n\${Architecture}", PACKAGE),
        prefix, cancelled = cancelled)
    if (query.exit != 0 || query.output.trim().lines() !=
        listOf("install ok installed", manifest.version, ARCH)) return null
    if (localModelSha256(executable, cancelled) != manifest.executableSha256) return null
    if (execute("llama-server", listOf("--version"), prefix, cancelled = cancelled).exit != 0) {
      throw IOException("运行时不能在此设备上执行。")
    }
    return executable
  }

  @Synchronized
  fun install(cancelled: () -> Boolean, permittedNetwork: () -> Boolean, onInstallTransaction: () -> Unit): File {
    verifiedExecutable(cancelled)?.let { return it }
    if (prefixState() != PrefixState.READY) throw IOException("ACS 终端底座未就绪，未修改现有环境。")
    val arch = execute("dpkg", listOf("--print-architecture"), prefix, cancelled = cancelled)
    if (arch.exit != 0 || arch.output.trim() != ARCH) throw IOException("运行时只支持 arm64 终端底座。")
    directory.mkdirs()
    val work = Files.createTempDirectory(directory.toPath(), "apt-").toFile()
    try {
      val deb = try {
        download(work) { cancelled() || !permittedNetwork() }
      } catch (e: CancellationException) {
        if (!cancelled() && !permittedNetwork()) {
          throw CancellationException("当前网络需要确认，运行时下载已暂停。")
        }
        throw e
      }
      val offlineDir = File(work, "offline").apply { mkdir() }
      val offline = aptConfig(offlineDir)
      // apt 2.8.4 的 --no-download 在模拟时接受任意本地路径，真正解包时却只在
      // Dir::Cache::archives 里解析绝对路径。只移入本次已校验的包，不使用全局缓存。
      val archive = Files.move(deb.toPath(), File(offlineDir, "archives/${manifest.filename}").toPath())
      val audit = execute("dpkg", listOf("--audit"), work, cancelled = cancelled)
      if (audit.exit != 0 || audit.output.isNotBlank()) {
        throw IOException("现有软件包未配置完整，请先在终端检查 apt/dpkg 状态。")
      }
      val args = listOf("--no-download", "--no-remove", "--no-install-recommends", "--reinstall",
          "install", archive.toString())
      val simulation = execute("apt-get", listOf("-s") + args, work, offline, cancelled)
      if (simulation.exit != 0 || !onlyRuntimeChanges(simulation.output, manifest.version)) {
        throw IOException("运行时安装将影响其它软件包，已取消。请检查终端的软件包状态。")
      }
      if (cancelled()) throw CancellationException()
      onInstallTransaction()
      // dpkg 正在修改前缀时不杀进程；停止请求在事务收尾后处理。
      val install = execute("apt-get", listOf("-y") + args, work, offline, timeoutSeconds = null)
      if (install.exit != 0) {
        if (install.output.contains("lock", ignoreCase = true)) {
          throw IOException("终端正在安装其它软件包，请稍后重试。")
        }
        throw IOException("运行时安装失败，未启动模型。请检查终端的软件包状态。")
      }
      if (cancelled()) throw CancellationException()
      return verifiedExecutable(cancelled) ?: throw IOException("已安装的运行时校验失败。")
    } finally {
      work.deleteRecursively()
    }
  }

  private fun download(work: File, cancelled: () -> Boolean): File {
    var mismatch = false
    for ((position, source) in sources().withIndex()) {
      if (cancelled()) throw CancellationException()
      val attempt = File(work, "source-$position").apply { mkdir() }
      val config = aptConfig(attempt, source)
      if (execute("apt-get", listOf("update"), attempt, config, cancelled, 45).exit != 0) continue
      if (execute("apt-get", listOf("download", "$PACKAGE=${manifest.version}"),
              attempt, config, cancelled, 120).exit != 0) continue
      val deb = File(attempt, manifest.filename)
      if (!deb.isFile || Files.isSymbolicLink(deb.toPath()) || deb.length() != manifest.bytes ||
          localModelSha256(deb, cancelled) != manifest.sha256) {
        mismatch = true
        continue
      }
      val header = execute("dpkg-deb", listOf("-f", deb.absolutePath, "Package", "Version", "Architecture"),
          attempt, cancelled = cancelled)
      if (header.exit == 0 && header.output.trim().lines().toSet() == setOf(
              "Package: $PACKAGE", "Version: ${manifest.version}", "Architecture: $ARCH")) return deb
      mismatch = true
    }
    throw IOException(if (mismatch) "运行时包未通过校验。" else "ACS apt 源暂不可用或尚未发布此版本。")
  }

  private fun aptConfig(work: File, source: String? = null): File {
    val list = File(work, "sources.list").apply {
      writeText(source?.let { "deb [trusted=yes] $it stable main\n" }.orEmpty())
    }
    val lists = File(work, "lists").apply { mkdir() }
    val archives = File(work, "archives").apply { mkdir() }
    val proxy = source?.let { AppProxy.proxyFor(URI(it).host) }
    return File(work, "apt.conf").apply {
      writeText(buildString {
        appendLine("Dir::Etc::main \"/dev/null\";")
        appendLine("Dir::Etc::parts \"-\";")
        appendLine("Dir::Etc::sourcelist \"${list.absolutePath}\";")
        appendLine("Dir::Etc::sourceparts \"-\";")
        appendLine("Dir::Etc::preferences \"/dev/null\";")
        appendLine("Dir::Etc::preferencesparts \"-\";")
        appendLine("Dir::State::status \"${statusFile.absolutePath}\";")
        appendLine("Dir::State::lists \"${lists.absolutePath}/\";")
        appendLine("Dir::Cache::archives \"${archives.absolutePath}/\";")
        appendLine("Dir::Cache::pkgcache \"\";")
        appendLine("Dir::Cache::srcpkgcache \"\";")
        appendLine("Acquire::https::Timeout \"15\";")
        appendLine("Acquire::Retries \"0\";")
        appendLine("APT::Update::Error-Mode \"any\";")
        appendLine("DPkg::Lock::Timeout \"0\";")
        val proxyAddress = proxy?.address() as? InetSocketAddress
        if (proxy?.type() == Proxy.Type.HTTP && proxyAddress != null) {
          val uri = URI("http", null, proxyAddress.hostString, proxyAddress.port, null, null, null)
          appendLine("Acquire::https::Proxy \"$uri\";")
        }
      })
    }
  }

  private fun execute(
      binary: String,
      args: List<String>,
      work: File,
      config: File? = null,
      cancelled: () -> Boolean = { false },
      timeoutSeconds: Long? = 20,
  ): Result {
    if (cancelled()) throw CancellationException()
    val builder = ProcessBuilder(listOf(File(prefix, "bin/$binary").absolutePath) + args)
        .directory(work).redirectErrorStream(true)
    builder.environment().apply {
      remove("LD_PRELOAD")
      remove("APT_CONFIG")
      put("PREFIX", prefix.absolutePath)
      put("PATH", "${File(prefix, "bin").absolutePath}:/system/bin")
      put("HOME", Environment.HOME.absolutePath)
      put("TMPDIR", Environment.TMP_DIR.absolutePath)
      put("LD_LIBRARY_PATH", File(prefix, "lib").absolutePath)
      put("LC_ALL", "C")
      put("DEBIAN_FRONTEND", "noninteractive")
      if (config != null) put("APT_CONFIG", config.absolutePath)
    }
    val process = builder.start()
    process.outputStream.close()
    val output = StringBuilder()
    val drain = Thread {
      runCatching {
        process.inputStream.bufferedReader().use { stream ->
          val buffer = CharArray(2048)
          while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            if (output.length < 64 * 1024) output.append(buffer, 0, n)
          }
        }
      }
    }.apply { isDaemon = true; start() }
    val started = System.nanoTime()
    while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
      if (cancelled() || (timeoutSeconds != null &&
              System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(timeoutSeconds))) {
        process.destroyForcibly()
        process.waitFor(2, TimeUnit.SECONDS)
        drain.join(1000)
        if (cancelled()) throw CancellationException()
        return Result(-1, "")
      }
    }
    drain.join(2000)
    if (drain.isAlive || output.length >= 64 * 1024) return Result(-1, "")
    return Result(process.exitValue(), output.toString())
  }

  private data class Result(val exit: Int, val output: String)
  private data class Manifest(val version: String, val bytes: Long, val sha256: String, val executableSha256: String) {
    val filename: String get() = "${PACKAGE}_${version}_${ARCH}.deb"
  }

  companion object {
    private const val PACKAGE = "acs-llama-server"
    private const val ARCH = "aarch64"
    private const val EXPECTED_PREFIX = "/data/data/dev.acs.ide/files/usr"

    /**
     * 运行时包按 [EXPECTED_PREFIX] 编译，前缀必须就是那个目录。按文件身份（设备号 + inode）比较，
     * 不比较路径字符串：新系统的应用挂载命名空间里 `/data/user/0` 是 bind mount 而非符号链接，
     * `canonicalFile` 不会把它解析成 `/data/data`。任一方不存在或无法访问时视为不一致。
     */
    internal fun isExpectedPrefix(prefix: File, expected: File): Boolean =
        runCatching { Files.isSameFile(prefix.toPath(), expected.toPath()) }.getOrDefault(false)
    private const val DIRECT = "https://github.com/706412584/android-acs/raw/dev/apt"
    private const val GITEE = "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/raw/master/apt"

    private fun sources(): List<String> {
      val github = listOf(DIRECT) + MirrorSources.GITHUB_PROXY_PREFIXES.map { it + DIRECT }
      return if (MirrorSources.prefersGitee()) listOf(GITEE) + github else github + GITEE
    }

    internal fun onlyRuntimeChanges(output: String, version: String): Boolean {
      val install = Regex("^Inst ${Regex.escape(PACKAGE)}(?:\\s+\\[[^]]+])? \\(${Regex.escape(version)}(?:\\s|\\)).*")
      val configure = Regex("^Conf ${Regex.escape(PACKAGE)} \\(${Regex.escape(version)}(?:\\s|\\)).*")
      val changes = output.lineSequence().filter {
        it.startsWith("Inst ") || it.startsWith("Conf ") || it.startsWith("Remv ") || it.startsWith("Purg ")
      }.toList()
      return changes.count(install::matches) == 1 && changes.count(configure::matches) == 1 && changes.size == 2
    }

    private fun cleanBootstrapDirectory(prefix: File): Boolean {
      if (!prefix.exists()) return !Files.isSymbolicLink(prefix.toPath())
      val harmless = setOf("tmp", "bin", "lib", "share", "share/acside.properties", "etc", "etc/termux",
          "etc/termux/termux.env", "etc/termux/termux.env.tmp")
      fun clean(folder: File): Boolean = folder.listFiles()?.all { entry ->
        !Files.isSymbolicLink(entry.toPath()) && entry.relativeTo(prefix).invariantSeparatorsPath in harmless &&
            (if (entry.isDirectory) clean(entry) else entry.isFile && entry.length() == 0L)
      } == true
      return !Files.isSymbolicLink(prefix.toPath()) && clean(prefix)
    }
  }
}
