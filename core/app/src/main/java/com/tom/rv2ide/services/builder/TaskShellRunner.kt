package com.tom.rv2ide.services.builder

import android.content.Context
import android.util.Log
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.utils.UbuntuEnvironment
import java.io.File

/**
 * 非 Gradle shell 任务的统一后端执行器。
 *
 * <p>选择 Ubuntu 时通过 proot 容器执行；未安装或执行环境不可用时由调用方按原
 * Termux 路径运行（这里返回 null 表示“不应使用 Ubuntu”，调用方走 Termux）。
 */
object TaskShellRunner {

  private const val TAG = "TaskShellRunner"

  data class UbuntuResult(
      val success: Boolean,
      val output: String,
      val exitCode: Int,
      val failure: String? = null,
  )

  /**
   * 在 Ubuntu 后端执行一条命令；当前生效后端不是 Ubuntu 或环境未安装时返回 null。
   *
   * @param commandLine shell 命令字符串（由调用方按 shell 规则拼好）
   * @param projectDir 项目目录，按原路径绑定进容器
   */
  @JvmStatic
  fun runInUbuntuIfSelected(
      context: Context,
      projectDir: File?,
      commandLine: String,
      timeoutMs: Long,
      onLine: ((String) -> Unit)? = null,
  ): UbuntuResult? {
    val backend = TaskBackendPrefs.resolve(context, projectDir)
    if (backend != TaskBackendPrefs.BACKEND_UBUNTU) return null
    if (!UbuntuEnvironment.isInstalled(context)) {
      Log.w(TAG, "任务选择了 Ubuntu 后端，但 Ubuntu 环境未安装，回退到 Termux")
      onLine?.invoke("[task] Ubuntu 环境未安装，回退 Termux 后端")
      return null
    }
    val container = UbuntuEnvironment.container(context)
    val builder = StringBuilder()
    val result =
        container.run(
            command = container.shellCommand(commandLine, projectDir?.let { guestPathFor(it) }),
            cwd = projectDir?.absolutePath,
            timeoutMs = timeoutMs,
            onOutput = { line ->
              synchronized(builder) { builder.appendLine(line) }
              onLine?.invoke(line)
            },
        )
    val output = builder.toString().ifBlank { result.stdout }
    return UbuntuResult(
        success = result.isSuccess,
        output = output,
        exitCode = result.exitCode,
        failure = result.failure,
    )
  }

  /**
   * 项目目录在容器内外路径一致（[LinuxContainer.run] 会把 cwd 按原路径绑定）。
   * 仅做空值兜底，路径必须是绝对路径。
   */
  private fun guestPathFor(dir: File): String =
      runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
}
