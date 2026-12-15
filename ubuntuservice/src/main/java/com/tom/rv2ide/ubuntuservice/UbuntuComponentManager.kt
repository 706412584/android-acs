/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntuservice

import android.content.Context
import android.os.PowerManager
import com.tom.rv2ide.proot.LinuxContainer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 独立 Ubuntu 服务 App 的组件安装/卸载入口。
 *
 * <p>组件安装在同一个内置 rootfs 里（首次使用时自动解压），通过 apt 下载；同一时刻只允许
 * 一个组件操作，避免 dpkg/apt 锁冲突。
 */
object UbuntuComponentManager {

  private const val PREFS_NAME = "ubuntu_components"
  private const val KEY_CUSTOM = "custom_packages"
  private const val OPERATION_TIMEOUT_MS = 20 * 60 * 1000L
  private val lock = Any()
  private val busy = AtomicBoolean(false)

  @JvmStatic fun isBusy(): Boolean = busy.get()

  data class ComponentResult(
      val success: Boolean,
      val exitCode: Int,
      val message: String,
  )

  private fun prefs(context: Context) =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** 用户通过「自定义安装」成功安装过的包（卸载成功后从列表移除）。 */
  @JvmStatic
  fun customPackages(context: Context): List<String> {
    val raw = prefs(context).getString(KEY_CUSTOM, "") ?: ""
    return raw
        .split('\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() && ComponentCatalog.isValidPackageName(it) }
        .distinct()
  }

  private fun saveCustomPackages(context: Context, packages: List<String>) {
    val valid =
        packages
            .map { it.trim() }
            .filter { it.isNotEmpty() && ComponentCatalog.isValidPackageName(it) }
            .distinct()
            .takeLast(64)
    prefs(context).edit().putString(KEY_CUSTOM, valid.joinToString("\n")).apply()
  }

  /** 读取当前内核 rootfs 的 dpkg 状态（纯文件读取，无需启动 proot）。 */
  @JvmStatic
  fun installedPackages(context: Context): Set<String> {
    return try {
      val container = LinuxContainer(context.applicationContext)
      val status = File(container.rootfs, "var/lib/dpkg/status")
      if (!status.isFile) {
        return emptySet()
      }
      ComponentCatalog.parseInstalled(status.readText(Charsets.UTF_8))
    } catch (_: Exception) {
      emptySet()
    }
  }

  @JvmStatic
  fun isInstalled(context: Context, component: UbuntuComponent): Boolean =
      component.isInstalled(installedPackages(context))

  @JvmStatic
  fun installComponent(
      context: Context,
      component: UbuntuComponent,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult = installPackages(context, component.packages, onLog)

  @JvmStatic
  fun uninstallComponent(
      context: Context,
      component: UbuntuComponent,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult = uninstallPackages(context, component.packages, onLog)

  @JvmStatic
  @JvmOverloads
  fun installPackages(
      context: Context,
      packages: List<String>,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult {
    val valid =
        try {
          ComponentCatalog.requireValidPackages(packages)
        } catch (e: IllegalArgumentException) {
          return ComponentResult(false, -1, e.message ?: "包名不合法")
        }
    return runScript(context, ComponentCatalog.installScript(valid), onLog)
  }

  @JvmStatic
  @JvmOverloads
  fun uninstallPackages(
      context: Context,
      packages: List<String>,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult {
    val valid =
        try {
          ComponentCatalog.requireValidPackages(packages)
        } catch (e: IllegalArgumentException) {
          return ComponentResult(false, -1, e.message ?: "包名不合法")
        }
    return runScript(context, ComponentCatalog.uninstallScript(valid), onLog)
  }

  /** 自定义下载安装：解析并校验用户输入的 apt 包名，安装成功后记入自定义列表。 */
  @JvmStatic
  @JvmOverloads
  fun installCustom(
      context: Context,
      rawInput: String?,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult {
    val packages =
        ComponentCatalog.parsePackageInput(rawInput)
            ?: return ComponentResult(
                false,
                -1,
                "包名不合法或为空：仅支持字母数字与 . + _ : ~ = -，空格/逗号分隔，最多 30 个",
            )
    val result = installPackages(context, packages, onLog)
    if (result.success) {
      synchronized(lock) { saveCustomPackages(context, customPackages(context) + packages) }
    }
    return result
  }

  /** 卸载自定义安装的包；成功后同时从自定义列表移除。 */
  @JvmStatic
  @JvmOverloads
  fun uninstallCustom(
      context: Context,
      packages: List<String>,
      onLog: ((String) -> Unit)? = null,
  ): ComponentResult {
    val valid = packages.map { it.trim() }.filter { it.isNotEmpty() && ComponentCatalog.isValidPackageName(it) }
    if (valid.isEmpty()) {
      return ComponentResult(false, -1, "没有可卸载的包")
    }
    val result = uninstallPackages(context, valid, onLog)
    if (result.success) {
      synchronized(lock) {
        val remaining = customPackages(context).filterNot { it in valid }
        saveCustomPackages(context, remaining)
      }
    }
    return result
  }

  private fun runScript(
      context: Context,
      script: String,
      onLog: ((String) -> Unit)?,
  ): ComponentResult {
    if (!busy.compareAndSet(false, true)) {
      return ComponentResult(false, -1, "已有组件操作进行中，请等待完成")
    }
    val wakeLock = acquireWakeLock(context)
    try {
      synchronized(lock) {
        try {
          val container = BundledRootfs.ensureInstalled(context) { line -> onLog?.invoke(line) }
          runCatching { container.heal() }
          val result =
              container.run(
                  command = container.shellCommand(script, "/root"),
                  timeoutMs = OPERATION_TIMEOUT_MS,
                  onOutput = { line -> onLog?.invoke(line) },
                  onErrorOutput = { line -> onLog?.invoke(line) },
              )
          if (result.isSuccess) {
            return ComponentResult(true, result.exitCode, "")
          }
          val detail =
              when {
                result.failure != null -> result.failure ?: "执行失败"
                result.timedOut -> "组件操作超时"
                result.cancelled -> "组件操作已取消"
                else -> {
                  val tail =
                      (result.stderr.ifBlank { result.stdout })
                          .trim()
                          .lineSequence()
                          .lastOrNull { it.isNotBlank() } ?: ""
                  if (tail.isEmpty()) "退出码 ${result.exitCode}"
                  else "退出码 ${result.exitCode}：$tail"
                }
              }
          return ComponentResult(false, result.exitCode, detail)
        } catch (e: Exception) {
          val message = e.message ?: e.javaClass.simpleName
          onLog?.invoke("操作失败：$message")
          return ComponentResult(false, -1, message)
        }
      }
    } finally {
      releaseWakeLock(wakeLock)
      busy.set(false)
    }
  }

  private fun acquireWakeLock(context: Context): PowerManager.WakeLock? {
    return try {
      val power =
          context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
              ?: return null
      power
          .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ubuntuservice:component")
          .apply {
            setReferenceCounted(false)
            // 比操作超时略长，避免下载中被休眠策略中断；finally 会释放。
            acquire(OPERATION_TIMEOUT_MS + 60_000L)
          }
    } catch (_: Throwable) {
      null
    }
  }

  private fun releaseWakeLock(lock: PowerManager.WakeLock?) {
    if (lock == null) return
    runCatching {
      if (lock.isHeld) {
        lock.release()
      }
    }
  }
}
