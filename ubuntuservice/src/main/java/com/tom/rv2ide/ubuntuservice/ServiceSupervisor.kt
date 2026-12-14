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

package com.tom.rv2ide.ubuntuservice

import android.content.Context
import com.tom.rv2ide.proot.Binding
import com.tom.rv2ide.proot.FakeProcFiles
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProcessTree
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

/**
 * 长期运行的 proot 服务管理器。
 *
 * <p>负责：首次启动时安装内置 rootfs、同步站点资源、用 proot 启动常驻服务进程、
 * 持续把输出写入日志文件与内存缓冲区、等待端口就绪，以及停止时清理整棵进程树。
 */
class ServiceSupervisor(private val context: Context, private val spec: ServiceSpec) {

  enum class State {
    STOPPED,
    INSTALLING,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
  }

  interface Listener {
    fun onState(state: State, message: String?)

    fun onLog(line: String)
  }

  companion object {
    private const val READY_TIMEOUT_MS = 30_000L
    private const val READY_POLL_MS = 200L
    private const val CONNECT_TIMEOUT_MS = 300
    private const val DRAIN_JOIN_MS = 1_000L
  }

  @Volatile
  var state: State = State.STOPPED
    private set

  @Volatile
  var lastError: String? = null
    private set

  @Volatile private var listener: Listener? = null

  private val appContext = context.applicationContext
  private val lock = Any()
  private val logLock = Any()
  private val logBuffer = LogBuffer()

  private var process: Process? = null
  private var fakeProc: FakeProcFiles? = null
  private var writer: BufferedWriter? = null
  private var outputThread: Thread? = null

  fun setListener(listener: Listener?) {
    this.listener = listener
  }

  fun snapshotLog(): List<String> = logBuffer.snapshot()

  fun logFile(): File = File(appContext.filesDir, "logs/service.log")

  /** 阻塞式启动；由服务的单线程 worker 调用。 */
  fun start() {
    synchronized(lock) {
      if (process != null ||
          state == State.RUNNING ||
          state == State.STARTING ||
          state == State.INSTALLING) {
        return
      }
      lastError = null
      try {
        if (!isPortAvailable(spec.port)) {
          throw IOException("端口 ${spec.port} 已被占用")
        }

        openLogWriter()
        logLine("=== 启动服务 ${spec.id}（端口 ${spec.port}） ===")

        transition(State.INSTALLING, "准备 Ubuntu 运行环境…")
        val container =
            BundledRootfs.ensureInstalled(appContext) { status -> logLine(status) }

        transition(State.STARTING, "启动服务…")
        container.sweepLeftoverProcesses()
        container.heal()

        val siteDir = BundledRootfs.syncSite(appContext, spec)
        val siteCanonical = siteDir.canonicalPath

        val proc =
            FakeProcFiles.open(
                cacheDir = appContext.filesDir,
                key = spec.id,
                isAlive = {
                  val current = process
                  current == null || current.isAlive
                },
            )
        fakeProc = proc

        val argv =
            container.terminalArgv(
                container.shellCommand(spec.command, spec.workDir),
                bindings = listOf(Binding(siteCanonical, spec.workDir)),
                workDir = spec.workDir,
                fakeProcBinds = proc.binds,
            )
        val env = container.terminalEnvironment()

        val started =
            try {
              ProcessBuilder(argv)
                  .apply {
                    environment().clear()
                    environment().putAll(env)
                    redirectErrorStream(true)
                  }
                  .start()
            } catch (e: IOException) {
              throw IOException("启动 proot 失败：${e.message ?: e.javaClass.simpleName}", e)
            }
        process = started

        logLine("服务进程已启动，等待端口 ${spec.port} 就绪…")
        val drainer =
            Thread({ drainOutput(started) }, "ubuntu-service-output").apply {
              isDaemon = true
              start()
            }
        outputThread = drainer

        awaitReady(started)

        transition(State.RUNNING, "服务已启动（端口 ${spec.port}）")
      } catch (e: Exception) {
        val error = e.message ?: e.javaClass.simpleName
        lastError = error
        logLine("启动失败：$error")
        val interrupted = e is InterruptedException
        cleanupProcess(DRAIN_JOIN_MS)
        if (interrupted) {
          Thread.currentThread().interrupt()
        }
        notifyState(State.FAILED, error)
      }
    }
  }

  fun stop() {
    synchronized(lock) {
      if (process == null && state == State.STOPPED) {
        return
      }
      transition(State.STOPPING, "正在停止服务…")
      cleanupProcess(DRAIN_JOIN_MS)
      transition(State.STOPPED, "服务已停止")
    }
  }

  private fun transition(newState: State, message: String?) {
    if (message != null) {
      logLine(message)
    }
    notifyState(newState, message)
  }

  private fun notifyState(newState: State, message: String?) {
    state = newState
    val current = listener
    if (current != null) {
      try {
        current.onState(newState, message)
      } catch (_: Throwable) {
        // 监听器异常不能影响服务本身。
      }
    }
  }

  private fun logLine(line: String) {
    logBuffer.addLine(line)
    synchronized(logLock) {
      val current = writer
      if (current != null) {
        try {
          current.write(line)
          current.newLine()
          current.flush()
        } catch (_: IOException) {
          // 日志文件写入失败不影响服务运行。
        }
      }
    }
    val currentListener = listener
    if (currentListener != null) {
      try {
        currentListener.onLog(line)
      } catch (_: Throwable) {
        // 监听器异常不能影响服务本身。
      }
    }
  }

  private fun openLogWriter() {
    val file = logFile()
    val dir = file.parentFile
    if (dir != null && !dir.exists() && !dir.mkdirs()) {
      throw IOException("无法创建日志目录：${dir.absolutePath}")
    }
    val opened =
        BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8))
    synchronized(logLock) { writer = opened }
  }

  private fun closeWriter() {
    synchronized(logLock) {
      val current = writer
      writer = null
      if (current != null) {
        runCatching { current.flush() }
        runCatching { current.close() }
      }
    }
  }

  private fun drainOutput(proc: Process) {
    try {
      BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
        while (true) {
          val line = reader.readLine() ?: break
          logLine(line)
        }
      }
    } catch (_: IOException) {
      // 进程被结束时流会关闭，属于正常情况。
    }
  }

  private fun awaitReady(proc: Process) {
    val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
    while (true) {
      if (!proc.isAlive) {
        val exitCode = runCatching { proc.exitValue() }.getOrDefault(-1)
        throw IOException("服务进程提前退出（退出码 $exitCode）")
      }
      if (canConnect(spec.port)) {
        return
      }
      val remaining = deadline - System.currentTimeMillis()
      if (remaining <= 0) {
        throw IOException("等待端口 ${spec.port} 就绪超时")
      }
      Thread.sleep(minOf(READY_POLL_MS, remaining))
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

  private fun cleanupProcess(joinMs: Long) {
    val currentProcess = process
    if (currentProcess != null) {
      runCatching { ProcessTree.terminate(currentProcess) }
    }
    val currentFakeProc = fakeProc
    fakeProc = null
    if (currentFakeProc != null) {
      runCatching { currentFakeProc.close() }
    }
    val drainer = outputThread
    outputThread = null
    if (drainer != null && drainer !== Thread.currentThread()) {
      runCatching { drainer.join(joinMs) }
    }
    process = null
    closeWriter()
  }
}
