/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import android.content.Context
import com.tom.rv2ide.ai.tool.ProcessTreeReaper
import com.tom.rv2ide.proot.ProcessTree
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级的 Ubuntu 常驻服务管理器。
 *
 * <p>每个服务用一条 proot 进程运行，输出持续写入 `filesDir/ubuntu/services/<id>.log`；
 * 启动会阻塞等待端口就绪（最多 12 秒），调用方应放在后台线程。进程存活状态不依赖
 * 进程内的 `Process.isAlive` 单一来源，`status()`/`list()` 会顺带刷新已退出的进程。
 */
object UbuntuServiceManager {

  enum class State {
    STOPPED,
    STARTING,
    RUNNING,
    FAILED,
  }

  data class Status @JvmOverloads constructor(
      val id: String,
      val state: State,
      val pid: Int? = null,
      val port: Int? = null,
      val lastError: String? = null,
      val logFile: String? = null,
  )

  private const val READY_TIMEOUT_MS = 12_000L
  private const val READY_POLL_MS = 200L
  private const val CONNECT_TIMEOUT_MS = 300
  private const val DRAIN_JOIN_MS = 1_000L
  private const val MAX_SERVICE_LOG_BYTES = 2L * 1024 * 1024
  private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")

  private class Runtime(val spec0: UbuntuServiceSpec, val logFile: File) {
    @Volatile var spec: UbuntuServiceSpec = spec0
    @Volatile var process: Process? = null
    @Volatile var pid: Int? = null
    /** 每次启动注入的进程树清理令牌；proot 异常退出后用它回收被 init 收养的子进程。 */
    @Volatile var token: String = ""
    @Volatile var state: State = State.STOPPED
    @Volatile var lastError: String? = null
    @Volatile var startedAt: Long = 0L
    @Volatile var userStopped: Boolean = false
    val opLock = Any()
    val logLock = Any()
    @Volatile var writer: BufferedWriter? = null
    @Volatile var outputThread: Thread? = null
    @Volatile var listener: ((String) -> Unit)? = null
  }

  private val runtimes = ConcurrentHashMap<String, Runtime>()
  private val mapLock = Any()
  private val orphansCleaned = AtomicBoolean(false)

  /** 当前有存活进程的受管服务数量；破坏性 rootfs 操作前要检查。 */
  @JvmStatic
  fun runningCount(): Int = runtimes.values.count { it.process?.isAlive == true }

  @JvmStatic
  @JvmOverloads
  fun start(context: Context, spec: UbuntuServiceSpec, onLog: ((String) -> Unit)? = null): Status {
    val app = context.applicationContext
    if (!ID_PATTERN.matches(spec.id) || spec.command.isBlank()) {
      return Status(
          spec.id,
          State.FAILED,
          port = spec.port,
          lastError = "服务配置无效（id 或 command 为空/不合法）",
          logFile = UbuntuPaths.serviceLogFile(app, spec.id).absolutePath,
      )
    }
    val logFile = UbuntuPaths.serviceLogFile(app, spec.id)
    val runtime =
        synchronized(mapLock) {
          runtimes[spec.id]
              ?: Runtime(spec, logFile).also { it.spec = spec; runtimes[spec.id] = it }
        }
    synchronized(runtime.opLock) {
      runtime.spec = spec
      runtime.userStopped = false
      runtime.listener = onLog
      try {
        if (!UbuntuEnvironment.isInstalled(app)) {
          val message =
              "Ubuntu 环境未安装。请先安装 Ubuntu（install_build_tool tool=ubuntu 或 构建环境→工具链）。"
          runtime.state = State.FAILED
          runtime.lastError = message
          runtime.pid = null
          writeLog(runtime, "启动失败：$message")
          audit(app, "service_start", "${spec.id}: $message", false)
          return buildStatus(runtime)
        }

        val existing = runtime.process
        if (existing != null && existing.isAlive) {
          if (runtime.state == State.STOPPED) {
            runtime.state = State.RUNNING
          }
          if (spec.autoRestart) UbuntuServiceKeepAliveService.start(app)
          return buildStatus(runtime)
        }

        // 清理上一次的残留（已退出的进程、输出线程、日志 writer）。
        cleanupLocked(runtime)
        runtime.state = State.STARTING
        runtime.lastError = null
        runtime.pid = null
        runtime.startedAt = System.currentTimeMillis()

        val port = spec.port
        if (port != null && !isPortAvailable(port)) {
          val message = "端口 $port 已被占用"
          runtime.state = State.FAILED
          runtime.lastError = message
          writeLog(runtime, "启动失败：$message")
          audit(app, "service_start", "${spec.id}: $message", false)
          if (spec.autoRestart) UbuntuServiceKeepAliveService.start(app)
          return buildStatus(runtime)
        }

        try {
          openLogWriter(runtime)
        } catch (e: IOException) {
          val message = "无法打开日志文件：${e.message ?: e.javaClass.simpleName}"
          runtime.state = State.FAILED
          runtime.lastError = message
          audit(app, "service_start", "${spec.id}: $message", false)
          if (spec.autoRestart) UbuntuServiceKeepAliveService.start(app)
          return buildStatus(runtime)
        }
        writeLog(runtime, "=== 启动服务 ${spec.id}（端口 ${port ?: "无"}）===")

        val container = UbuntuEnvironment.container(app)
        if (orphansCleaned.compareAndSet(false, true)) {
          runCatching { container.sweepLeftoverProcesses() }
        }
        runCatching { container.heal() }

        val process: Process =
            try {
              val argv =
                  container.terminalArgv(
                      guestCommand = container.shellCommand(spec.command, "/root"),
                      workDir = "/root",
                  )
              val env = container.terminalEnvironment()
              val token = ProcessTreeReaper.newToken()
              runtime.token = token
              ProcessBuilder(argv)
                  .apply {
                    environment().clear()
                    environment().putAll(env)
                    environment()[ProcessTreeReaper.TOKEN_ENV] = token
                    redirectErrorStream(true)
                  }
                  .start()
            } catch (e: Exception) {
              val message = "启动 proot 失败：${e.message ?: e.javaClass.simpleName}"
              runtime.state = State.FAILED
              runtime.lastError = message
              writeLog(runtime, "启动失败：$message")
              closeWriter(runtime)
              audit(app, "service_start", "${spec.id}: $message", false)
              if (spec.autoRestart) UbuntuServiceKeepAliveService.start(app)
              return buildStatus(runtime)
            }

        runtime.process = process
        runtime.pid = ProcessTree.pidOf(process)
        val drainer =
            Thread({ drainOutput(runtime, process) }, "ubuntu-service-${spec.id}")
                .apply {
                  isDaemon = true
                  start()
                }
        runtime.outputThread = drainer

        if (port != null) {
          var ready = false
          val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
          while (true) {
            if (!process.isAlive) {
              return failEarlyExit(app, runtime, process, drainer)
            }
            if (canConnect(port)) {
              ready = true
              break
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            try {
              Thread.sleep(minOf(READY_POLL_MS, remaining))
            } catch (_: InterruptedException) {
              Thread.currentThread().interrupt()
              break
            }
          }
          if (!process.isAlive) {
            return failEarlyExit(app, runtime, process, drainer)
          }
          runtime.state = State.RUNNING
          runtime.lastError = null
          if (ready) {
            writeLog(runtime, "服务已就绪（端口 $port，pid ${runtime.pid ?: "?"}）")
          } else {
            writeLog(runtime, "等待端口 $port 就绪超时，进程仍在运行（pid ${runtime.pid ?: "?"}）")
          }
        } else {
          // 无端口服务：给进程一个极短窗口暴露立即退出（如命令不存在）。
          try {
            Thread.sleep(150)
          } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
          }
          if (!process.isAlive) {
            return failEarlyExit(app, runtime, process, drainer)
          }
          runtime.state = State.RUNNING
          runtime.lastError = null
          writeLog(runtime, "服务进程已启动（pid ${runtime.pid ?: "?"}）")
        }

        audit(
            app,
            "service_start",
            "${spec.id} pid=${runtime.pid} port=${port ?: "-"} state=${runtime.state}",
            runtime.state == State.RUNNING,
        )
        if (spec.autoRestart) {
          UbuntuServiceKeepAliveService.start(app)
        }
        return buildStatus(runtime)
      } finally {
        runtime.listener = null
      }
    }
  }

  /**
   * keepalive 自动重启入口：如果用户显式 stop 过该服务（userStopped），不再拉起。
   */
  @JvmStatic
  fun restartAutoService(context: Context, spec: UbuntuServiceSpec): Status {
    val runtime = runtimes[spec.id]
    if (runtime != null && runtime.userStopped) {
      return status(context, spec.id)
    }
    return start(context, spec)
  }

  private fun failEarlyExit(
      app: Context,
      runtime: Runtime,
      process: Process,
      drainer: Thread,
  ): Status {
    val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
    val message = "服务进程提前退出（退出码 $exitCode）"
    runtime.state = State.FAILED
    writeLog(runtime, "启动失败：$message")
    reapRuntimeTree(runtime)
    if (drainer !== Thread.currentThread()) {
      runCatching { drainer.join(DRAIN_JOIN_MS) }
    }
    runtime.outputThread = null
    runtime.process = null
    runtime.pid = null
    closeWriter(runtime)
    val logTail = tailLog(runtime.logFile, 15)
    runtime.lastError = if (logTail.isEmpty()) message else "$message\n$logTail"
    audit(app, "service_start", "${runtime.spec.id}: $message", false)
    if (runtime.spec.autoRestart) {
      UbuntuServiceKeepAliveService.start(app)
    }
    return buildStatus(runtime)
  }

  @JvmStatic
  fun stop(context: Context, id: String): Status {
    val app = context.applicationContext
    val runtime = runtimes[id]
    if (runtime == null) {
      val spec = UbuntuServiceProfiles.findSpec(app, id)
      cleanupKeepAliveIfIdle(app)
      return Status(
          id,
          State.STOPPED,
          port = spec?.port,
          logFile = UbuntuPaths.serviceLogFile(app, id).absolutePath,
      )
    }
    synchronized(runtime.opLock) {
      runtime.userStopped = true
      runtime.listener = null
      runtime.state = State.STOPPED
      runtime.lastError = null
      writeLog(runtime, "服务已停止")
      val process = runtime.process
      reapRuntimeTree(runtime)
      if (process != null) {
        runCatching { process.destroyForcibly() }
      }
      val drainer = runtime.outputThread
      runtime.outputThread = null
      if (drainer != null && drainer !== Thread.currentThread()) {
        runCatching { drainer.join(DRAIN_JOIN_MS) }
      }
      runtime.process = null
      runtime.pid = null
      closeWriter(runtime)
      runtime.state = State.STOPPED
      audit(app, "service_stop", "$id stopped", true)
    }
    cleanupKeepAliveIfIdle(app)
    return status(app, id)
  }

  @JvmStatic
  fun status(context: Context, id: String): Status {
    val app = context.applicationContext
    val runtime = runtimes[id]
    if (runtime != null) {
      return buildStatus(runtime)
    }
    val spec = UbuntuServiceProfiles.findSpec(app, id)
    return Status(
        id,
        State.STOPPED,
        port = spec?.port,
        logFile = UbuntuPaths.serviceLogFile(app, id).absolutePath,
    )
  }

  @JvmStatic
  fun list(context: Context): List<Status> {
    val app = context.applicationContext
    val out = ArrayList<Status>()
    val seen = HashSet<String>()
    for (spec in UbuntuServiceProfiles.listSpecs(app)) {
      seen.add(spec.id)
      val runtime = runtimes[spec.id]
      if (runtime != null) {
        out.add(buildStatus(runtime))
      } else {
        out.add(
            Status(
                spec.id,
                State.STOPPED,
                port = spec.port,
                logFile = UbuntuPaths.serviceLogFile(app, spec.id).absolutePath,
            ),
        )
      }
    }
    for ((id, runtime) in runtimes) {
      if (!seen.contains(id)) {
        out.add(buildStatus(runtime))
      }
    }
    return out
  }

  /** 运行时/配置里的服务定义；都没有时返回 null。 */
  @JvmStatic
  fun spec(context: Context, id: String): UbuntuServiceSpec? {
    val app = context.applicationContext
    return runtimes[id]?.spec ?: UbuntuServiceProfiles.findSpec(app, id)
  }

  @JvmStatic
  @JvmOverloads
  fun logs(context: Context, id: String, maxLines: Int = 200): String {
    val app = context.applicationContext
    val runtime = runtimes[id]
    val file = runtime?.logFile ?: UbuntuPaths.serviceLogFile(app, id)
    if (!file.isFile) return ""
    val limit = maxLines.coerceIn(1, 5_000)
    return tailLog(file, limit)
  }

  private fun tailLog(file: File, maxLines: Int): String {
    if (!file.isFile) return ""
    return try {
      file.readLines(Charsets.UTF_8).takeLast(maxLines).joinToString("\n")
    } catch (_: Exception) {
      ""
    }
  }

  @JvmStatic
  fun stopAll(context: Context) {
    val app = context.applicationContext
    val ids = runtimes.keys.toList()
    for (id in ids) {
      stop(app, id)
    }
    cleanupKeepAliveIfIdle(app)
    runCatching { UbuntuServiceKeepAliveService.stop(app) }
  }

  @JvmStatic
  fun previewUrl(context: Context, id: String): String? {
    val spec = spec(context, id) ?: return null
    val port = spec.port ?: return null
    return runCatching { LocalPreview.previewUrl(port) }.getOrNull()
  }

  @JvmStatic
  fun cleanupOrphans(context: Context) {
    val app = context.applicationContext
    runCatching { UbuntuEnvironment.container(app).sweepLeftoverProcesses() }
    orphansCleaned.set(true)
    audit(app, "service_cleanup_orphans", "sweepLeftoverProcesses", true)
  }

  /** 仍需要 keepalive 看护的服务（用户显式 stop 过的排除）。 */
  @JvmStatic
  fun desiredAutoRestartSpecs(context: Context): List<UbuntuServiceSpec> {
    val out = ArrayList<UbuntuServiceSpec>()
    for (runtime in runtimes.values) {
      val spec = runtime.spec
      if (spec.autoRestart && !runtime.userStopped) {
        out.add(spec)
      }
    }
    return out
  }

  private fun cleanupKeepAliveIfIdle(context: Context) {
    val anyDesired = runtimes.values.any { it.spec.autoRestart && !it.userStopped }
    if (!anyDesired) {
      runCatching { UbuntuServiceKeepAliveService.stop(context) }
    }
  }

  private fun buildStatus(runtime: Runtime): Status {
    val process = runtime.process
    if (process != null && !process.isAlive) {
      val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
      if (!runtime.userStopped &&
          (runtime.state == State.RUNNING || runtime.state == State.STARTING)) {
        runtime.state = State.FAILED
        runtime.lastError = "服务进程已退出（退出码 $exitCode）"
        writeLog(runtime, "服务进程已退出（退出码 $exitCode）")
      } else if (runtime.state == State.RUNNING || runtime.state == State.STARTING) {
        runtime.state = State.STOPPED
      }
      reapRuntimeTree(runtime)
      runtime.process = null
      runtime.pid = null
      val drainer = runtime.outputThread
      runtime.outputThread = null
      if (drainer != null && drainer !== Thread.currentThread()) {
        runCatching { drainer.join(300) }
      }
      closeWriter(runtime)
    }
    return Status(
        runtime.spec.id,
        runtime.state,
        runtime.pid,
        runtime.spec.port,
        runtime.lastError,
        runtime.logFile.absolutePath,
    )
  }

  private fun cleanupLocked(runtime: Runtime) {
    val process = runtime.process
    reapRuntimeTree(runtime)
    if (process != null) {
      runCatching { process.destroyForcibly() }
    }
    val drainer = runtime.outputThread
    runtime.outputThread = null
    if (drainer != null && drainer !== Thread.currentThread()) {
      runCatching { drainer.join(DRAIN_JOIN_MS) }
    }
    runtime.process = null
    runtime.pid = null
    closeWriter(runtime)
  }

  /**
   * 按启动令牌回收服务进程树。
   *
   * <p>只杀 proot 主进程时，客户机里的子进程（如 sleep/python）会被 init 收养继续运行；
   * 令牌由 proot 传给所有后代，即使主进程已退出也能扫出来清掉。没有令牌时回退到
   * 基于 ppid 的 [ProcessTree.terminate]。
   */
  private fun reapRuntimeTree(runtime: Runtime) {
    val token = runtime.token
    val process = runtime.process
    if (token.isNotEmpty()) {
      runCatching { ProcessTreeReaper.reap(token, process, 500L) }
      runtime.token = ""
    } else if (process != null) {
      runCatching { ProcessTree.terminate(process) }
    }
  }

  private fun openLogWriter(runtime: Runtime) {
    runtime.logFile.parentFile?.mkdirs()
    if (runtime.logFile.isFile && runtime.logFile.length() > MAX_SERVICE_LOG_BYTES) {
      val old = File(runtime.logFile.parentFile, runtime.logFile.name + ".old")
      runCatching {
        old.delete()
        runtime.logFile.renameTo(old)
      }
    }
    val opened = BufferedWriter(OutputStreamWriter(FileOutputStream(runtime.logFile, true), Charsets.UTF_8))
    synchronized(runtime.logLock) { runtime.writer = opened }
  }

  private fun closeWriter(runtime: Runtime) {
    synchronized(runtime.logLock) {
      val current = runtime.writer
      runtime.writer = null
      if (current != null) {
        runCatching { current.flush() }
        runCatching { current.close() }
      }
    }
  }

  private fun drainOutput(runtime: Runtime, process: Process) {
    try {
      BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
        while (true) {
          val line = reader.readLine() ?: break
          writeLog(runtime, line)
        }
      }
    } catch (_: IOException) {
      // 进程结束时流被关闭，属于正常情况。
    }
  }

  private fun writeLog(runtime: Runtime, line: String) {
    synchronized(runtime.logLock) {
      val writer = runtime.writer
      if (writer != null) {
        try {
          writer.write(line)
          writer.newLine()
          writer.flush()
        } catch (_: IOException) {
          // 写日志失败不影响服务本体。
        }
      } else {
        runCatching {
          runtime.logFile.parentFile?.mkdirs()
          FileOutputStream(runtime.logFile, true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
          }
        }
      }
    }
    val listener = runtime.listener
    if (listener != null) {
      runCatching { listener(line) }
    }
  }

  private fun isPortAvailable(port: Int): Boolean =
      try {
        ServerSocket().use { socket ->
          socket.reuseAddress = true
          socket.bind(InetSocketAddress("127.0.0.1", port))
        }
        true
      } catch (_: IOException) {
        false
      }

  private fun canConnect(port: Int): Boolean =
      try {
        Socket().use { socket ->
          socket.connect(InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS)
          true
        }
      } catch (_: IOException) {
        false
      }

  private fun audit(context: Context, action: String, detail: String, success: Boolean) {
    runCatching { UbuntuAuditLog.record(context, action, detail, success) }
  }
}
