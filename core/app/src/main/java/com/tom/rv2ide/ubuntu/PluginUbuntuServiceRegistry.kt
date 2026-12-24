/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntu

import android.content.Context
import com.tom.rv2ide.ai.tool.ProcessTreeReaper
import com.tom.rv2ide.proot.Binding
import com.tom.rv2ide.proot.ProcessTree
import com.tom.rv2ide.services.builder.deleteWithoutFollowingLinks
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceState
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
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

/**
 * Plugin-owned Ubuntu (proot) services: one-shot commands live on the container, long-running
 * services live here under a `(pluginId, id)` key.
 *
 * <p>Deliberately separate from [UbuntuServiceManager]: plugin services never enter
 * `services.json`, the global service list, the AI `ubuntu_service` tool or the keep-alive
 * notification, and they cannot accidentally collide with a built-in service id. Logs go to
 * `filesDir/ubuntu/plugin-services/<sha256(pluginId) prefix>/<id>.log`.
 *
 * <p>Services are not persisted. They live as long as the app process and the plugin stays
 * enabled; [stopAllForPlugin] (called when the plugin is disabled or unloaded) and [stopAll]
 * (called before the rootfs is uninstalled) stop them.
 */
object PluginUbuntuServiceRegistry {
  const val MAX_ACTIVE_SERVICES_PER_PLUGIN = 2
  const val MAX_ACTIVE_SERVICES_TOTAL = 6
  const val MAX_TRACKED_SERVICES_PER_PLUGIN = 8

  private const val READY_POLL_MS = 200L
  private const val CONNECT_TIMEOUT_MS = 300
  private const val START_EARLY_EXIT_GRACE_MS = 150L
  private const val DRAIN_JOIN_MS = 1_000L
  private const val MAX_SERVICE_LOG_BYTES = 2L * 1024 * 1024
  private const val MAX_LOG_CHARS = 64 * 1024
  private const val MAX_LOG_LINES = 500

  private data class Key(
    val pluginId: String,
    val id: String,
  )

  private class Runtime(
    val key: Key,
    val logFile: File,
    val appContext: Context,
  ) {
    @Volatile var state: UbuntuServiceState = UbuntuServiceState.STOPPED

    @Volatile var process: Process? = null

    @Volatile var pid: Int? = null

    @Volatile var token: String = ""

    @Volatile var lastError: String? = null

    @Volatile var port: Int? = null

    @Volatile var portReady: Boolean? = null

    @Volatile var userStopped: Boolean = false
    val opLock = Any()
    val logLock = Any()

    @Volatile var writer: BufferedWriter? = null

    @Volatile var outputThread: Thread? = null
  }

  private val lock = Any()
  private val runtimes = LinkedHashMap<Key, Runtime>()
  private val pluginLocks = ConcurrentHashMap<String, Any>()

  /** Active plugin services (starting or running) across all plugins. */
  @JvmStatic
  fun runningCount(): Int =
    synchronized(lock) {
      runtimes.values.count { isActive(it) }
    }

  suspend fun start(
    context: Context,
    pluginId: String,
    serviceId: String,
    command: String,
    workingDirectory: File,
    port: Int?,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuServiceStartResult =
    withContext(Dispatchers.IO) {
      startBlocking(context.applicationContext, pluginId, serviceId, command, workingDirectory, port, timeoutMs, isCancelled)
    }

  private fun startBlocking(
    app: Context,
    pluginId: String,
    serviceId: String,
    command: String,
    workingDirectory: File,
    port: Int?,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuServiceStartResult {
    val installed = runCatching { UbuntuEnvironment.isInstalled(app) }.getOrDefault(false)
    if (!installed) {
      return UbuntuServiceStartResult.Failed(UbuntuFailure.UBUNTU_NOT_INSTALLED, "Ubuntu is not installed")
    }
    val canonicalDir =
      try {
        workingDirectory.canonicalFile
      } catch (e: Exception) {
        return UbuntuServiceStartResult.Failed(
          UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND,
          "Invalid working directory: ${e.message ?: e.javaClass.simpleName}",
        )
      }
    if (!canonicalDir.isDirectory) {
      return UbuntuServiceStartResult.Failed(
        UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND,
        "Working directory does not exist: $canonicalDir",
      )
    }
    if (isCancelled()) throw CancellationException("Ubuntu service start cancelled")

    val key = Key(pluginId, serviceId)
    val logFile = UbuntuPaths.pluginServiceLogFile(app, pluginId, serviceId)
    val runtime: Runtime
    synchronized(lock) {
      val existing = runtimes[key]
      // A stopAllForPlugin() from a quick disable→enable may still be reaping the old process.
      // Finish its teardown here so a restart never reuses (or is killed by) that runtime.
      if (existing != null && existing.userStopped) {
        synchronized(existing.opLock) { stopLocked(existing) }
      }
      if (existing != null && (existing.state == UbuntuServiceState.STARTING || existing.state == UbuntuServiceState.RUNNING)) {
        val process = existing.process
        if (process != null && !process.isAlive) {
          synchronized(existing.opLock) { refreshLocked(existing) }
        } else {
          return UbuntuServiceStartResult.Started(buildStatus(existing))
        }
      }
      val pluginActive = runtimes.values.count { it.key.pluginId == pluginId && isActive(it) }
      if (pluginActive >= MAX_ACTIVE_SERVICES_PER_PLUGIN) {
        return UbuntuServiceStartResult.Failed(
          UbuntuFailure.SERVICE_LIMIT,
          "Plugin already has $MAX_ACTIVE_SERVICES_PER_PLUGIN services running",
        )
      }
      val totalActive = runtimes.values.count { isActive(it) }
      if (totalActive >= MAX_ACTIVE_SERVICES_TOTAL) {
        return UbuntuServiceStartResult.Failed(
          UbuntuFailure.SERVICE_LIMIT,
          "The IDE already has $MAX_ACTIVE_SERVICES_TOTAL plugin services running",
        )
      }
      if (port != null && !isPortAvailable(port)) {
        return UbuntuServiceStartResult.Failed(
          UbuntuFailure.SERVICE_START_FAILED,
          "Port $port is already in use",
          existing?.let { buildStatus(it) },
        )
      }

      val rt = existing ?: Runtime(key, logFile, app).also { runtimes[key] = it }
      rt.state = UbuntuServiceState.STARTING
      rt.userStopped = false
      rt.lastError = null
      rt.port = port
      rt.portReady = null
      rt.process = null
      rt.pid = null
      rt.token = ""
      runtime = rt
      evictOverflowLocked(pluginId, keep = key)
    }

    var process: Process? = null
    synchronized(runtime.opLock) {
      if (isCancelled() || runtime.userStopped) {
        stopLocked(runtime)
        throw CancellationException("Ubuntu service start cancelled")
      }
      try {
        openLogWriter(runtime)
        writeLog(runtime, "=== 启动插件服务 ${key.id}（端口 ${port ?: "无"}）===")
        val container = UbuntuEnvironment.container(app)
        runCatching { container.heal() }
        val argv =
          container.terminalArgv(
            guestCommand = container.shellCommand(command, canonicalDir.path),
            bindings = listOf(Binding.same(canonicalDir.path)),
            workDir = "/",
          )
        val env = LinkedHashMap(container.terminalEnvironment())
        val newToken = ProcessTreeReaper.newToken()
        runtime.token = newToken
        env[ProcessTreeReaper.TOKEN_ENV] = newToken
        val builder =
          ProcessBuilder(argv).apply {
            environment().clear()
            environment().putAll(env)
            redirectErrorStream(true)
          }
        val started = builder.start()
        process = started
        runtime.process = started
        runtime.pid = ProcessTree.pidOf(started)
        val drainer =
          Thread({ drainOutput(runtime, started) }, "plugin-ubuntu-service-${key.id.take(20)}").apply {
            isDaemon = true
            start()
          }
        runtime.outputThread = drainer
      } catch (e: Exception) {
        val message = "启动 proot 失败：${e.message ?: e.javaClass.simpleName}"
        runtime.state = UbuntuServiceState.FAILED
        runtime.lastError = message
        runtime.process = null
        runtime.pid = null
        runtime.token = ""
        writeLog(runtime, "启动失败：$message")
        closeWriter(runtime)
        audit(runtime.appContext, "plugin_ubuntu_service_start", "$pluginId/$serviceId failed", false)
        return UbuntuServiceStartResult.Failed(UbuntuFailure.SERVICE_START_FAILED, message, buildStatus(runtime))
      }
    }
    val started =
      process ?: return UbuntuServiceStartResult.Failed(
        UbuntuFailure.SERVICE_START_FAILED,
        "Service process did not start",
        buildStatus(runtime),
      )

    var ready = false
    if (port != null) {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (true) {
        if (isCancelled() || runtime.userStopped) return cancelStart(runtime, isCancelled)
        if (!started.isAlive) return failEarlyExit(runtime, started)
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
          return cancelStart(runtime, isCancelled)
        }
      }
    } else {
      try {
        Thread.sleep(START_EARLY_EXIT_GRACE_MS)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return cancelStart(runtime, isCancelled)
      }
    }
    if (isCancelled() || runtime.userStopped) return cancelStart(runtime, isCancelled)
    if (!started.isAlive) return failEarlyExit(runtime, started)

    synchronized(runtime.opLock) {
      if (isCancelled() || runtime.userStopped) {
        stopLocked(runtime)
        if (isCancelled()) throw CancellationException("Ubuntu service start cancelled")
        return UbuntuServiceStartResult.Failed(
          UbuntuFailure.SERVICE_START_FAILED,
          "Service stopped while starting",
          buildStatus(runtime),
        )
      }
      runtime.state = UbuntuServiceState.RUNNING
      runtime.lastError = null
      runtime.portReady = if (port != null) ready else null
      if (port != null) {
        if (ready) {
          writeLog(runtime, "服务已就绪（端口 $port，pid ${runtime.pid ?: "?"}）")
        } else {
          writeLog(runtime, "等待端口 $port 就绪超时，进程仍在运行（pid ${runtime.pid ?: "?"}）")
        }
      } else {
        writeLog(runtime, "服务进程已启动（pid ${runtime.pid ?: "?"}）")
      }
      audit(
        runtime.appContext,
        "plugin_ubuntu_service_start",
        "$pluginId/$serviceId pid=${runtime.pid} port=${port ?: "-"} state=RUNNING",
        true,
      )
      return UbuntuServiceStartResult.Started(buildStatus(runtime))
    }
  }

  suspend fun stop(
    context: Context,
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus? =
    withContext(Dispatchers.IO) {
      val runtime =
        synchronized(lock) { runtimes[Key(pluginId, serviceId)] } ?: return@withContext null
      synchronized(runtime.opLock) { stopLocked(runtime) }
      audit(context.applicationContext, "plugin_ubuntu_service_stop", "$pluginId/$serviceId stopped", true)
      buildStatus(runtime)
    }

  suspend fun status(
    context: Context,
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus? =
    withContext(Dispatchers.IO) {
      val runtime =
        synchronized(lock) { runtimes[Key(pluginId, serviceId)] } ?: return@withContext null
      synchronized(runtime.opLock) { refreshLocked(runtime) }
      buildStatus(runtime)
    }

  suspend fun list(
    context: Context,
    pluginId: String,
  ): List<UbuntuServiceStatus> =
    withContext(Dispatchers.IO) {
      val matching = synchronized(lock) { runtimes.values.filter { it.key.pluginId == pluginId } }
      matching.map { runtime ->
        synchronized(runtime.opLock) { refreshLocked(runtime) }
        buildStatus(runtime)
      }
    }

  suspend fun logs(
    context: Context,
    pluginId: String,
    serviceId: String,
    maxLines: Int,
  ): UbuntuLogs? =
    withContext(Dispatchers.IO) {
      val runtime =
        synchronized(lock) { runtimes[Key(pluginId, serviceId)] } ?: return@withContext null
      readLogTail(runtime.logFile, maxLines)
    }

  /**
   * Stops all of [pluginId]'s services without blocking the caller; the process trees are reaped
   * on a background thread. Called when the plugin is disabled or unloaded.
   */
  @JvmStatic
  fun stopAllForPlugin(pluginId: String) {
    val targets =
      synchronized(lock) {
        runtimes.values.filter { it.key.pluginId == pluginId }.onEach { it.userStopped = true }
      }
    if (targets.isEmpty()) return
    val thread =
      Thread({
        val opLock = pluginLocks.computeIfAbsent(pluginId) { Any() }
        synchronized(opLock) {
          for (runtime in targets) {
            synchronized(runtime.opLock) { stopLocked(runtime) }
          }
        }
        audit(
          targets.first().appContext,
          "plugin_ubuntu_service_stop_all",
          "plugin=$pluginId services=${targets.size}",
          true,
        )
      }, "plugin-ubuntu-stop-all")
    thread.isDaemon = true
    thread.start()
  }

  /** Deletes [pluginId]'s service logs after its services were stopped; runs on a background thread. */
  @JvmStatic
  fun removePluginData(
    context: Context,
    pluginId: String,
  ) {
    val app = context.applicationContext
    val thread =
      Thread({
        val opLock = pluginLocks.computeIfAbsent(pluginId) { Any() }
        synchronized(opLock) {
          val targets = synchronized(lock) { runtimes.values.filter { it.key.pluginId == pluginId } }
          for (runtime in targets) {
            synchronized(runtime.opLock) { stopLocked(runtime) }
          }
          synchronized(lock) { runtimes.keys.removeAll { it.pluginId == pluginId } }
          val dir = UbuntuPaths.pluginServiceDir(app, pluginId)
          val root = UbuntuPaths.pluginServicesRoot(app)
          val dirPath = runCatching { dir.canonicalFile.toPath() }.getOrNull()
          val rootPath = runCatching { root.canonicalFile.toPath() }.getOrNull()
          if (dirPath != null && rootPath != null && dirPath != rootPath && dirPath.startsWith(rootPath)) {
            deleteWithoutFollowingLinks(dir)
          }
        }
      }, "plugin-ubuntu-remove-data")
    thread.isDaemon = true
    thread.start()
  }

  /**
   * Stops every plugin service synchronously. Called before the Ubuntu rootfs is uninstalled so no
   * plugin process is still writing to it.
   */
  @JvmStatic
  fun stopAll(): Int {
    val targets = synchronized(lock) { runtimes.values.toList() }
    var stopped = 0
    for (runtime in targets) {
      synchronized(runtime.opLock) {
        if (runtime.state != UbuntuServiceState.STOPPED || runtime.process != null) {
          stopLocked(runtime)
          stopped++
        }
      }
    }
    return stopped
  }

  private fun isActive(runtime: Runtime): Boolean {
    val process = runtime.process
    return runtime.state == UbuntuServiceState.STARTING ||
      runtime.state == UbuntuServiceState.RUNNING ||
      (process != null && process.isAlive)
  }

  private fun cancelStart(
    runtime: Runtime,
    isCancelled: () -> Boolean,
  ): UbuntuServiceStartResult {
    synchronized(runtime.opLock) { stopLocked(runtime) }
    if (isCancelled()) throw CancellationException("Ubuntu service start cancelled")
    return UbuntuServiceStartResult.Failed(
      UbuntuFailure.SERVICE_START_FAILED,
      "Service stopped while starting",
      buildStatus(runtime),
    )
  }

  private fun failEarlyExit(
    runtime: Runtime,
    process: Process,
  ): UbuntuServiceStartResult =
    synchronized(runtime.opLock) {
      val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
      val message = "服务进程提前退出（退出码 $exitCode）"
      runtime.state = UbuntuServiceState.FAILED
      runtime.portReady = null
      writeLog(runtime, "启动失败：$message")
      reapRuntimeTree(runtime, runtime.process ?: process)
      val drainer = runtime.outputThread
      runtime.outputThread = null
      if (drainer != null && drainer !== Thread.currentThread()) {
        runCatching { drainer.join(DRAIN_JOIN_MS) }
      }
      runtime.process = null
      runtime.pid = null
      closeWriter(runtime)
      val tail = tailLog(runtime.logFile, 15)
      val full = if (tail.isEmpty()) message else "$message\n$tail"
      runtime.lastError = full
      audit(
        runtime.appContext,
        "plugin_ubuntu_service_start",
        "${runtime.key.pluginId}/${runtime.key.id} $message",
        false,
      )
      UbuntuServiceStartResult.Failed(UbuntuFailure.SERVICE_START_FAILED, full, buildStatus(runtime))
    }

  /** Stops [runtime]'s process tree. Callers hold [Runtime.opLock]. Idempotent. */
  private fun stopLocked(runtime: Runtime) {
    val process = runtime.process
    if (process == null && runtime.state == UbuntuServiceState.STOPPED) {
      runtime.userStopped = true
      closeWriter(runtime)
      return
    }
    runtime.userStopped = true
    writeLog(runtime, "服务已停止")
    reapRuntimeTree(runtime, process)
    if (process != null) runCatching { process.destroyForcibly() }
    val drainer = runtime.outputThread
    runtime.outputThread = null
    if (drainer != null && drainer !== Thread.currentThread()) {
      runCatching { drainer.join(DRAIN_JOIN_MS) }
    }
    runtime.process = null
    runtime.pid = null
    runtime.token = ""
    closeWriter(runtime)
    runtime.state = UbuntuServiceState.STOPPED
    runtime.portReady = null
    runtime.lastError = null
  }

  /** Refreshes [runtime] when its process exited on its own. Callers hold [Runtime.opLock]. */
  private fun refreshLocked(runtime: Runtime) {
    val process = runtime.process ?: return
    if (process.isAlive) return
    val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
    if (runtime.state == UbuntuServiceState.RUNNING || runtime.state == UbuntuServiceState.STARTING) {
      if (runtime.userStopped) {
        runtime.state = UbuntuServiceState.STOPPED
      } else {
        runtime.state = UbuntuServiceState.FAILED
        runtime.lastError = "服务进程已退出（退出码 $exitCode）"
        writeLog(runtime, "服务进程已退出（退出码 $exitCode）")
      }
      runtime.portReady = null
    }
    reapRuntimeTree(runtime, process)
    runtime.process = null
    runtime.pid = null
    val drainer = runtime.outputThread
    runtime.outputThread = null
    if (drainer != null && drainer !== Thread.currentThread()) {
      runCatching { drainer.join(300) }
    }
    closeWriter(runtime)
  }

  private fun reapRuntimeTree(
    runtime: Runtime,
    process: Process?,
  ) {
    val token = runtime.token
    if (token.isNotEmpty()) {
      runCatching { ProcessTreeReaper.reap(token, process, 500L) }
      runtime.token = ""
    } else if (process != null) {
      runCatching { ProcessTree.terminate(process) }
    }
  }

  private fun buildStatus(runtime: Runtime): UbuntuServiceStatus =
    UbuntuServiceStatus(
      id = runtime.key.id,
      state = runtime.state,
      pid = runtime.pid,
      port = runtime.port,
      portReady = runtime.portReady,
      lastError = runtime.lastError,
    )

  private fun evictOverflowLocked(
    pluginId: String,
    keep: Key,
  ) {
    val entries = runtimes.values.filter { it.key.pluginId == pluginId }
    if (entries.size <= MAX_TRACKED_SERVICES_PER_PLUGIN) return
    var excess = entries.size - MAX_TRACKED_SERVICES_PER_PLUGIN
    for (runtime in entries) {
      if (excess <= 0) break
      if (runtime.key == keep) continue
      if (runtime.state == UbuntuServiceState.STARTING || runtime.state == UbuntuServiceState.RUNNING) continue
      runtimes.remove(runtime.key)
      runCatching { runtime.logFile.delete() }
      excess--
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
      runCatching { current?.flush() }
      runCatching { current?.close() }
    }
  }

  private fun drainOutput(
    runtime: Runtime,
    process: Process,
  ) {
    try {
      BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
        while (true) {
          val line = reader.readLine() ?: break
          writeLog(runtime, line)
        }
      }
    } catch (_: IOException) {
      // The stream closes when the process ends.
    }
  }

  private fun writeLog(
    runtime: Runtime,
    line: String,
  ) {
    synchronized(runtime.logLock) {
      val writer = runtime.writer
      if (writer != null) {
        try {
          writer.write(line)
          writer.newLine()
          writer.flush()
        } catch (_: IOException) {
          // Logging must not break the service.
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
  }

  internal fun readLogTail(
    file: File,
    maxLines: Int,
  ): UbuntuLogs {
    if (!file.isFile) return UbuntuLogs("", false)
    val limit = maxLines.coerceIn(1, MAX_LOG_LINES)
    val text = runCatching { file.readLines(Charsets.UTF_8).takeLast(limit).joinToString("\n") }.getOrDefault("")
    return if (text.length <= MAX_LOG_CHARS) {
      UbuntuLogs(text, false)
    } else {
      UbuntuLogs(text.takeLast(MAX_LOG_CHARS), true)
    }
  }

  private fun tailLog(
    file: File,
    maxLines: Int,
  ): String {
    if (!file.isFile) return ""
    return runCatching { file.readLines(Charsets.UTF_8).takeLast(maxLines).joinToString("\n") }.getOrDefault("")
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

  private fun audit(
    context: Context,
    action: String,
    detail: String,
    success: Boolean,
  ) {
    runCatching { UbuntuAuditLog.record(context, action, detail, success) }
  }
}
