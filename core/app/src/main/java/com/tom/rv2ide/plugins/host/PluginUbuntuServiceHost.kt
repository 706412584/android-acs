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

import android.content.Context
import com.tom.rv2ide.ubuntu.PluginUbuntuServiceRegistry
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.manager.services.IdeUbuntuServiceImpl
import org.appdevforall.codeonthego.plugins.manager.services.UbuntuServiceHost
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
import java.io.File

/**
 * 插件 Ubuntu 服务（`IdeUbuntuService`）的宿主实现：一次性命令走 `LinuxContainer.run`，常驻服务
 * 走独立的 [PluginUbuntuServiceRegistry]（不复用共享 `UbuntuServiceManager`，插件服务不进全局
 * 服务列表、`services.json` 或 AI 工具）。
 */
class PluginUbuntuServiceHost private constructor(
  private val appContext: Context,
) : UbuntuServiceHost {
  override suspend fun isUbuntuInstalled(): Boolean =
    withContext(Dispatchers.IO) {
      runCatching { UbuntuEnvironment.isInstalled(appContext) }.getOrDefault(false)
    }

  override suspend fun runCommand(
    pluginId: String,
    command: String,
    workingDirectory: File,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuCommandResult =
    withContext(Dispatchers.IO) {
      val canonical = workingDirectory.canonicalPath
      val container = UbuntuEnvironment.container(appContext)
      val result =
        try {
          container.run(
            command = container.shellCommand(command, canonical),
            cwd = canonical,
            timeoutMs = timeoutMs,
            isCancelled = isCancelled,
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          return@withContext UbuntuCommandResult.Failed(
            UbuntuFailure.COMMAND_FAILED,
            e.message ?: e.javaClass.simpleName,
          )
        }
      if (result.cancelled || isCancelled()) throw CancellationException("Ubuntu command cancelled")
      val success = result.failure == null && !result.timedOut && result.exitCode == 0
      val failure = result.failure
      UbuntuAuditLog.record(
        appContext,
        "plugin_ubuntu_command",
        "plugin=$pluginId exit=${result.exitCode} timedOut=${result.timedOut} failure=${failure != null}",
        success,
      )
      when {
        failure != null -> {
          UbuntuCommandResult.Failed(UbuntuFailure.COMMAND_FAILED, failure)
        }

        result.timedOut -> {
          val (stdout, stdoutTruncated) = truncateOutputTail(result.stdout)
          val (stderr, stderrTruncated) = truncateOutputTail(result.stderr)
          UbuntuCommandResult.TimedOut(timeoutMs, stdout, stderr, stdoutTruncated, stderrTruncated)
        }

        else -> {
          val (stdout, stdoutTruncated) = truncateOutputTail(result.stdout)
          val (stderr, stderrTruncated) = truncateOutputTail(result.stderr)
          UbuntuCommandResult.Completed(
            result.exitCode,
            stdout,
            stderr,
            stdoutTruncated,
            stderrTruncated,
          )
        }
      }
    }

  override suspend fun startService(
    pluginId: String,
    serviceId: String,
    command: String,
    workingDirectory: File,
    port: Int?,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuServiceStartResult =
    PluginUbuntuServiceRegistry.start(
      appContext,
      pluginId,
      serviceId,
      command,
      workingDirectory,
      port,
      timeoutMs,
      isCancelled,
    )

  override suspend fun stopService(
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus? = PluginUbuntuServiceRegistry.stop(appContext, pluginId, serviceId)

  override suspend fun status(
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus? = PluginUbuntuServiceRegistry.status(appContext, pluginId, serviceId)

  override suspend fun list(pluginId: String): List<UbuntuServiceStatus> = PluginUbuntuServiceRegistry.list(appContext, pluginId)

  override suspend fun logs(
    pluginId: String,
    serviceId: String,
    maxLines: Int,
  ): UbuntuLogs? = PluginUbuntuServiceRegistry.logs(appContext, pluginId, serviceId, maxLines)

  override fun stopAllForPlugin(pluginId: String) {
    PluginUbuntuServiceRegistry.stopAllForPlugin(pluginId)
  }

  override fun removePluginData(pluginId: String) {
    PluginUbuntuServiceRegistry.removePluginData(appContext, pluginId)
  }

  companion object {
    private const val MAX_OUTPUT_CHARS = 64 * 1024

    @Volatile private var instance: PluginUbuntuServiceHost? = null

    /** 在 `PluginHostRuntime.initialize` 调用：创建宿主实现并注入 `IdeUbuntuServiceImpl`。 */
    @JvmStatic
    fun initialize(context: Context) {
      val host =
        instance
          ?: synchronized(this) {
            instance
              ?: PluginUbuntuServiceHost(context.applicationContext).also { instance = it }
          }
      IdeUbuntuServiceImpl.setServiceHost(host)
    }

    @JvmStatic fun getInstance(): PluginUbuntuServiceHost? = instance
  }
}

/** 命令输出保留尾部 [maxChars] 字符；返回是否发生了截断。 */
internal fun truncateOutputTail(
  text: String,
  maxChars: Int = 64 * 1024,
): Pair<String, Boolean> = if (text.length <= maxChars) text to false else text.takeLast(maxChars) to true
