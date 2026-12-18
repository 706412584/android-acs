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

package com.tom.rv2ide.plugins.host

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.termux.app.TermuxService
import com.termux.shared.shell.ShellUtils
import com.termux.terminal.TerminalSession
import com.tom.rv2ide.activities.TerminalActivity
import com.tom.rv2ide.utils.Environment
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.appdevforall.codeonthego.plugins.manager.services.IdeTerminalServiceImpl
import org.appdevforall.codeonthego.plugins.manager.services.LaunchedTerminalCommand
import org.appdevforall.codeonthego.plugins.manager.services.TerminalSessionLauncher
import org.appdevforall.codeonthego.plugins.services.TerminalCommandResult
import org.slf4j.LoggerFactory

/**
 * 01 P1：插件终端服务（`IdeTerminalService`）的宿主实现——在可见的 Termux 终端会话里运行
 * 插件命令。
 *
 * <p>实现要点：
 * - 通过 `bindService` 绑定进程内 `TermuxService`（与 `TerminalActivity` 共享同一服务），
 *   在服务里创建 bash 会话 `bash -l -c <command>`（会话名 = 插件展示名）；同时尽力打开
 *   `TerminalActivity` 让用户看到命令。
 * - 结果：后台协程轮询 `TerminalSession.isRunning`，退出后以
 *   `ShellUtils.getTerminalSessionTranscriptText` 取终端转录作为输出，返回
 *   `TerminalCommandResult.Completed(exitCode, output)`；等待超时返回 `Running(snapshot)`。
 * - `interrupt()`/`stopCommand`：向会话写 Ctrl-C（`0x03`），3 秒后仍未退出则 `finishIfRunning()`。
 * - 每条命令一个独立会话（不做空闲会话复用池；接口语义允许新开会话）。
 * - 命令历史：每插件保留最近 [HISTORY_PER_PLUGIN] 条已完成结果，供 `readCommand` 查询。
 */
class PluginTerminalLauncher private constructor(
    private val appContext: Context,
) : TerminalSessionLauncher {

  private val log = LoggerFactory.getLogger(PluginTerminalLauncher::class.java)

  private val mainHandler = Handler(Looper.getMainLooper())
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val lock = Any()

  @Volatile private var service: TermuxService? = null
  private var pending: CompletableDeferred<TermuxService?>? = null
  private var bound = false

  private val running = ConcurrentHashMap<String, RunningCommand>()
  private val completed = ConcurrentHashMap<String, CompletedRecord>()
  private val historyIds = ConcurrentHashMap<String, ArrayDeque<String>>()

  private val connection =
      object : ServiceConnection {
        override fun onServiceConnected(
            name: ComponentName?,
            binder: IBinder?,
        ) {
          val svc = (binder as? TermuxService.LocalBinder)?.service
          synchronized(lock) {
            service = svc
            pending?.complete(svc)
            pending = null
          }
          if (svc == null) log.warn("TermuxService binder did not carry a service")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
          synchronized(lock) { service = null }
        }
      }

  private suspend fun awaitService(): TermuxService? {
    service?.let { return it }
    val deferred = CompletableDeferred<TermuxService?>()
    synchronized(lock) {
      service?.let { return it }
      pending = deferred
      if (!bound) {
        mainHandler.post {
          val intent = Intent(appContext, TermuxService::class.java)
          runCatching { appContext.startService(intent) }
              .onFailure { log.warn("Could not start TermuxService", it) }
          val ok =
              runCatching { appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
                  .onFailure { log.warn("Could not bind TermuxService", it) }
                  .getOrDefault(false)
          synchronized(lock) {
            bound = ok
            if (!ok) {
              pending?.complete(null)
              pending = null
            }
          }
        }
      }
    }
    return withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) { deferred.await() }
  }

  override suspend fun launch(
      command: String,
      workingDirectory: java.io.File?,
      pluginId: String,
      sessionLabel: String,
  ): LaunchedTerminalCommand {
    val bash =
        Environment.BASH_SHELL?.takeIf { it.canExecute() }
            ?: return FailedCommand("The terminal environment is not installed")
    val svc = awaitService() ?: return FailedCommand("The Terminal is not available")
    val cwd = (workingDirectory ?: Environment.HOME)?.absolutePath
    val session =
        withContext(Dispatchers.Main) {
          runCatching {
                val termuxSession =
                    svc.createTermuxSession(
                        bash.absolutePath,
                        arrayOf("-l", "-c", command),
                        null,
                        cwd,
                        false,
                        sessionLabel,
                    ) ?: return@runCatching null
                val terminalSession = termuxSession.terminalSession
                // Without a TerminalView attached, nobody else initializes the emulator and
                // starts the child process (until then pid stays 0 and isRunning() lies).
                terminalSession.updateSize(DEFAULT_COLS, DEFAULT_ROWS)
                terminalSession
              }
              .onFailure { log.warn("Failed to create terminal session for plugin {}", pluginId, it) }
              .getOrNull()
        }
    if (session == null || session.pid <= 0) {
      return FailedCommand("The Terminal could not start a session")
    }

    // Best-effort: show the Terminal screen so the user sees the command (background starts may be
    // blocked by Android; the session still exists in the service either way).
    mainHandler.post {
      runCatching {
        appContext.startActivity(
            Intent(appContext, TerminalActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }
    }

    val commandId = "plug-${UUID.randomUUID().toString().take(8)}"
    val cmd = RunningCommand(commandId, pluginId, sessionLabel, session)
    running[commandId] = cmd
    cmd.start()
    log.info(
        "Plugin terminal command {} started for plugin {} in session '{}'",
        commandId,
        pluginId,
        sessionLabel)
    return cmd
  }

  override suspend fun read(
      pluginId: String,
      commandId: String,
  ): TerminalCommandResult? {
    val active = running[commandId]
    if (active != null && active.pluginId == pluginId) {
      return active.snapshot() ?: active.result.await()
    }
    return completed[commandId]?.takeIf { it.pluginId == pluginId }?.result
  }

  override suspend fun interrupt(
      pluginId: String,
      commandId: String,
  ): Deferred<TerminalCommandResult>? {
    val active = running[commandId] ?: return null
    if (active.pluginId != pluginId) return null
    active.interrupt()
    return active.result
  }

  private fun recordCompleted(
      pluginId: String,
      commandId: String,
      result: TerminalCommandResult.Completed,
  ) {
    completed[commandId] = CompletedRecord(pluginId, result)
    val ids = historyIds.computeIfAbsent(pluginId) { ArrayDeque() }
    synchronized(ids) {
      ids.addLast(commandId)
      while (ids.size > HISTORY_PER_PLUGIN) {
        val evicted = ids.removeFirst()
        completed.remove(evicted)
      }
    }
  }

  private data class CompletedRecord(
      val pluginId: String,
      val result: TerminalCommandResult.Completed,
  )

  private class FailedCommand(
      private val reason: String,
  ) : LaunchedTerminalCommand {
    override val started = CompletableDeferred<Unit>()
    override val result = CompletableDeferred<TerminalCommandResult>()

    init {
      started.complete(Unit)
      result.complete(TerminalCommandResult.NotStarted(reason))
    }

    override fun interrupt() {}

    override suspend fun snapshot(): TerminalCommandResult.Running? = null
  }

  private inner class RunningCommand(
      val commandId: String,
      val pluginId: String,
      val sessionName: String,
      private val session: TerminalSession,
  ) : LaunchedTerminalCommand {

    override val started = CompletableDeferred<Unit>()
    override val result = CompletableDeferred<TerminalCommandResult>()

    fun start() {
      started.complete(Unit)
      scope.launch {
        while (session.isRunning) delay(POLL_INTERVAL_MS)
        val exitCode = runCatching { session.exitStatus }.getOrDefault(-1)
        val completedResult =
            TerminalCommandResult.Completed(exitCode = exitCode, output = currentOutput())
        running.remove(commandId)
        recordCompleted(pluginId, commandId, completedResult)
        result.complete(completedResult)
        log.info(
            "Plugin terminal command {} for plugin {} exited with {}",
            commandId,
            pluginId,
            exitCode)
      }
    }

    fun currentOutput(): String =
        runCatching { ShellUtils.getTerminalSessionTranscriptText(session, true, false) }
            .getOrNull()
            .orEmpty()

    override fun interrupt() {
      if (!session.isRunning || session.pid <= 0) return
      runCatching { session.write(byteArrayOf(0x03), 0, 1) }
          .onFailure { log.warn("Failed to send Ctrl-C to terminal command {}", commandId, it) }
      // A command that ignores Ctrl-C would hold its session until the user ends it.
      scope.launch {
        delay(KILL_GRACE_MS)
        if (session.isRunning && session.pid > 0) runCatching { session.finishIfRunning() }
      }
    }

    override suspend fun snapshot(): TerminalCommandResult.Running? {
      if (!session.isRunning) return null
      return TerminalCommandResult.Running(commandId, sessionName, currentOutput())
    }
  }

  companion object {
    private const val SERVICE_BIND_TIMEOUT_MS = 5_000L
    private const val POLL_INTERVAL_MS = 120L
    private const val KILL_GRACE_MS = 3_000L
    private const val HISTORY_PER_PLUGIN = 16
    private const val DEFAULT_COLS = 120
    private const val DEFAULT_ROWS = 30

    @Volatile private var instance: PluginTerminalLauncher? = null

    /** 在 `PluginHostRuntime.initialize` 调用：创建启动器并注入 `IdeTerminalServiceImpl`。 */
    @JvmStatic
    fun initialize(context: Context) {
      val launcher =
          instance
              ?: synchronized(this) {
                instance
                    ?: PluginTerminalLauncher(context.applicationContext).also { instance = it }
              }
      IdeTerminalServiceImpl.setSessionLauncher(launcher)
    }

    @JvmStatic fun getInstance(): PluginTerminalLauncher? = instance
  }
}
