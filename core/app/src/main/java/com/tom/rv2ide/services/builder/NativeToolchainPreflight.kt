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

package com.tom.rv2ide.services.builder

import com.tom.rv2ide.handlers.system.AcsSdkPackageInstaller
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 原生工具链的「缺失预检」：构建/同步发起前，扫工程的 `ndkVersion` 与
 * `externalNativeBuild.cmake.version`，发现引用了本地没有的版本时，先用 ACS 镜像
 * 装好再放行——绕开 AGP 的 SDK 自动下载路径。
 *
 * <p><b>为什么必须预装（PJA110 实测，2026-12-13）</b>：工程引用本地缺失的
 * ndkVersion/cmake 时，AGP 会自己去 `dl.google.com` fetch repository 清单并下载。
 * 该域名在不可达网络下让同步**无限卡死**在 `Still waiting for package manifests
 * to be fetched remotely`（7 分钟零进展，连失败都到不了）；可达网络下下载到的也是
 * x86-64 宿主包（Google 仓库从未发布 arm64），arm64 设备上 exec 必挂。两条路都
 * 是死路——把「AGP 自动下载」换成「IDE 镜像下载 arm64」是唯一活路。
 *
 * <p><b>仓库事实</b>：AGP 的 SDK 仓库 URL 硬编码在 AGP 内部（SdkHandler →
 * RepositoryManager），不走 Gradle 仓库系统，init script 无法重定向；国内公共镜像
 * （阿里云 maven/mirrors、腾讯、清华）都没有镜像 Android SDK repository
 * （`repository2-3.xml` 路径实测全部 404）。因此换源只能在 App 层拦截。
 *
 * <p><b>不阻塞同步</b>：预检在 IO 协程跑，构建照常发起（fetch 卡死场景下同步
 * 本来就挂在 AGP 那边）；装完后调用方拿 [onInstalled] 重发一次同步兜回。安装是
 * 进程级幂等的：同一版本装完一次后，后续构建的预检直接放行。
 *
 * <p><b>超时与失败可见</b>：镜像装不上的网络下，安装失败只记日志与闪条——
 * 同步会照旧卡在 AGP 的 fetch（该场景无解），但至少日志里有明确原因可查。
 */
object NativeToolchainPreflight {

  private val log = LoggerFactory.getLogger(NativeToolchainPreflight::class.java)

  /** 一次进程生命周期内只对同一 (ndk|cmake, version) 尝试一次安装。 */
  private val attempted = ConcurrentHashMap.newKeySet<String>()

  /** gradle 文件里 `ndkVersion '30.0.16138531'` / `ndkVersion = "x"` 的两种形态（Groovy 空格 + Kotlin 赋值）。 */
  private val NDK_VERSION_REGEX = Regex("""ndkVersion\s*(?:[=:]\s*)?['"]([^'"]+)['"]""")

  /**
   * `cmake { version '4.5.1' }`（Groovy 空格）与 `cmake { version = "x" }`（Kotlin）。
   *
   * <p>`[^}]*` 的否定字符类天然含换行（无需 DOT_MATCHES_ALL）；version 后面的
   * `[=:]` 可有可无——Groovy DSL 是 `version 'x'` 直接接引号（首个单测实测踩过）。
   */
  private val CMAKE_VERSION_REGEX = Regex("""cmake\s*\{[^}]*?version\s*(?:[=:]\s*)?['"]([^'"]+)['"]""")

  /**
   * 预检并（必要时）预装。非阻塞——立即返回，安装完成后 [onInstalled] 回调
   * （主线程），调用方用它重发同步/构建。
   *
   * @param gradleRoot 含 `app/build.gradle(.kts)` 的 Gradle 根（Android 子目录）
   */
  fun ensureAsync(gradleRoot: File, onInstalled: () -> Unit = {}) {
    CoroutineScope(Dispatchers.IO).launch {
      val missing = scanMissing(gradleRoot)
      if (missing.isEmpty()) return@launch

      for ((component, version) in missing) {
        val key = "$component:$version"
        if (!attempted.add(key)) continue // 本进程已试过（成功/失败都算）
        log.info("[preflight] 工程引用本地缺失的 {} {}，尝试镜像安装", component, version)
        val ok =
            try {
              // AcsSdkPackageInstaller 目前不消费 context（仅签名占位）；
              // 用 Utils.getApp()（utilcodex 1.31.1 的 Application 全局引用，
              // 同库 ActivityUtils 已被 FlashbarUtils 运行时大量使用）。
              AcsSdkPackageInstaller.install(
                  com.blankj.utilcode.util.Utils.getApp(), component, version) { line ->
                    log.info("[preflight] {}", line)
                  }
            } catch (e: Exception) {
              log.warn("[preflight] 镜像安装 $component $version 失败", e)
              false
            }
        if (ok) {
          withContext(Dispatchers.Main) { onInstalled() }
          return@launch
        }
      }
    }
  }

  /**
   * 扫工程的 gradle 文件，找出**本地没有**的 ndk/cmake 版本。
   *
   * <p>只扫模块目录下的 `build.gradle` / `build.gradle.kts`（ndkVersion 与
   * externalNativeBuild 只会出现在模块构建脚本里），且模块目录只看一层
   * （`:app`、`:lib`——更深层的嵌套模块罕见，AGP 自动下载同样会触发，漏扫的
   * 极端场景退回到卡死现状，不会更糟）。
   */
  internal fun scanMissing(gradleRoot: File): List<Pair<String, String>> {
    val result = mutableListOf<Pair<String, String>>()
    val modules = gradleRoot.listFiles()?.filter { it.isDirectory } ?: return result
    for (module in modules) {
      for (name in listOf("build.gradle", "build.gradle.kts")) {
        val file = File(module, name)
        if (!file.isFile) continue
        val content =
            try {
              file.readText()
            } catch (e: Exception) {
              log.warn("[preflight] 读不了 {}", file, e)
              continue
            }
        NDK_VERSION_REGEX.findAll(content).map { it.groupValues[1] }.forEach { v ->
          if (v.isNotBlank() && !ndkInstalled(v)) result.add("ndk" to v)
        }
        CMAKE_VERSION_REGEX.findAll(content).map { it.groupValues[1] }.forEach { v ->
          if (v.isNotBlank() && !cmakeInstalled(v)) result.add("cmake" to v)
        }
        // 一个模块里都声明过了就不再扫同名文件（kts/groovy 并存的情况取第一个命中的）
        if (content.contains("ndkVersion") || content.contains("externalNativeBuild")) break
      }
    }
    return result
  }

  private fun ndkInstalled(version: String): Boolean =
      File(Environment.ANDROID_HOME, "ndk/$version/source.properties").isFile

  private fun cmakeInstalled(version: String): Boolean =
      File(Environment.ANDROID_HOME, "cmake/$version/source.properties").isFile ||
          File(Environment.ANDROID_HOME, "cmake/$version/bin/cmake").isFile
}
