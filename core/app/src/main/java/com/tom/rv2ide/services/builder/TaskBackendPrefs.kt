package com.tom.rv2ide.services.builder

import android.content.Context
import java.io.File

/**
 * Shell 任务后端偏好：全局默认 + 按项目覆盖。
 *
 * <p>Gradle 构建仍由 Tooling API/Termux 工具链执行，不从属于这个偏好；它作用于
 * shell 类任务与非 Gradle 依赖安装命令（例如 npm/flutter pub 安装）。
 */
object TaskBackendPrefs {

  const val BACKEND_TERMUX = "termux"
  const val BACKEND_UBUNTU = "ubuntu"
  const val DEFAULT_BACKEND = BACKEND_TERMUX

  private const val PREFS = "ai_agent_tools"
  private const val KEY_GLOBAL = "task_shell_backend"
  private const val KEY_PROJECT_PREFIX = "task_shell_backend:"

  fun normalizeBackend(value: String?): String =
      if (value == BACKEND_UBUNTU) BACKEND_UBUNTU else BACKEND_TERMUX

  private fun prefs(context: Context) =
      context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  @JvmStatic
  fun getGlobal(context: Context): String = normalizeBackend(prefs(context).getString(KEY_GLOBAL, null))

  @JvmStatic
  fun setGlobal(context: Context, backend: String) {
    prefs(context).edit().putString(KEY_GLOBAL, normalizeBackend(backend)).apply()
  }

  private fun keyFor(projectDir: File?): String? =
      projectDir
          ?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
          ?.takeIf { it.isNotBlank() }
          ?.let { KEY_PROJECT_PREFIX + it }

  /** 项目级选择；null 表示跟随全局。 */
  @JvmStatic
  fun getProject(context: Context, projectDir: File?): String? {
    val key = keyFor(projectDir) ?: return null
    val raw = prefs(context).getString(key, null)?.takeIf { it.isNotBlank() } ?: return null
    return normalizeBackend(raw)
  }

  @JvmStatic
  fun setProject(context: Context, projectDir: File?, backend: String?) {
    val key = keyFor(projectDir) ?: return
    val editor = prefs(context).edit()
    if (backend.isNullOrBlank()) {
      editor.remove(key)
    } else {
      editor.putString(key, normalizeBackend(backend))
    }
    editor.apply()
  }

  /** 实际生效的后端：项目级优先，否则全局。 */
  @JvmStatic
  fun resolve(context: Context, projectDir: File?): String =
      getProject(context, projectDir) ?: getGlobal(context)
}
