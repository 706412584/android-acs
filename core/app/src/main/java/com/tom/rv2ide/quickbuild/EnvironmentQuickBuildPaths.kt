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

package com.tom.rv2ide.quickbuild

import android.content.Context
import com.tom.rv2ide.quickbuild.data.QuickBuildPaths
import com.tom.rv2ide.services.builder.Aapt2Selector
import com.tom.rv2ide.utils.Environment
import java.io.File

/**
 * [QuickBuildPaths] backed by ACS's [Environment]. All quick-build artifacts stage under
 * `<ANDROIDIDE_HOME>/quickbuild/` (see [QuickBuildArtifactStager]); toolchain binaries reuse the
 * same discovery the tooling server uses.
 *
 * <p>Ported from CodeOnTheGo `EnvironmentQuickBuildPaths`, adapted to ACS:
 * - `javaBinary` comes from [DaemonJdkResolver] (a Java 21+ JDK; daemon is built for 21);
 * - `d8Jar` / `androidJar` are resolved from `$ANDROID_HOME/build-tools` and
 *   `$ANDROID_HOME/platforms` (not `Environment.ANDROID_JAR`, which is the fixed assets jar used by
 *   the LSP);
 * - `aapt2` uses [Aapt2Selector.effective] (bundled 37.0.0 / legacy 34.0.4).
 */
class EnvironmentQuickBuildPaths(
  private val context: Context,
) : QuickBuildPaths {

  internal val quickBuildHome: File
    get() = File(Environment.ANDROIDIDE_HOME, "quickbuild")

  val daemonDir: File
    get() = File(quickBuildHome, "daemon")

  /** 按需下载的 daemon zip 缓存（SHA-256 校验通过后落位；跨安装复用，更新 app 不必重下）。 */
  val daemonArchive: File
    get() = File(quickBuildHome, "quickbuild-daemon.zip")

  override val javaBinary: File
    get() = DaemonJdkResolver.resolve() ?: Environment.JAVA

  override val daemonJar: File
    get() = File(daemonDir, "quickbuild-daemon.jar")

  override val runtimeAar: File
    get() = File(quickBuildHome, "quickbuild-runtime.aar")

  /** Quick Build 专用 init script（由 [QuickBuildArtifactStager] 写出，嵌入插件 jar 路径）。 */
  val initScript: File
    get() = File(quickBuildHome, "acs-quickbuild.init.gradle")

  /** 随包的 Quick Build Gradle 插件 fat jar（见 tooling:plugin 的 quickBuildPluginJar）。 */
  val pluginJar: File
    get() = File(quickBuildHome, "acs-quickbuild-plugin.jar")

  override val aapt2: File
    get() =
        runCatching { Aapt2Selector.effective() }.getOrElse { Environment.AAPT2 }

  override val d8Jar: File
    get() =
        // Standard build-tools layout ships d8 as lib/d8.jar; fall back to a jar staged with
        // the daemon if absent.
        newestBuildTools()?.let { File(it, "lib/d8.jar") }?.takeIf { it.isFile }
            ?: File(daemonDir, "d8.jar")

  override val composeCompilerPlugin: File
    get() = File(daemonDir, "compose-compiler-plugin.jar")

  override val androidJar: File
    get() = newestPlatformAndroidJar() ?: Environment.ANDROID_JAR

  /**
   * Per-project scratch trees on app-private ext4 storage, off the project's FUSE-backed
   * `/storage/emulated` tree. `noBackupFilesDir` rather than `filesDir`: the trees are large,
   * regenerated every session, and must never ride Android Auto Backup.
   */
  override val projectScratchRoot: File
    get() = File(context.noBackupFilesDir, "quickbuild-scratch")

  override fun daemonEnvironment(): Map<String, String> {
    val env = HashMap<String, String>()
    // Same base env the Gradle builds get (JAVA_HOME, ANDROID_HOME, HOME, ...); built from
    // scratch, never inherited from the app process.
    Environment.putEnvironment(env, false)
    return env
  }

  private fun newestBuildTools(): File? =
      versionedDirs(File(Environment.ANDROID_HOME, "build-tools")).lastOrNull()

  private fun newestPlatformAndroidJar(): File? =
      versionedDirs(File(Environment.ANDROID_HOME, "platforms"))
          .asReversed()
          .map { File(it, "android.jar") }
          .firstOrNull { it.isFile }

  /** Directories sorted by their numeric version components (`35.0.0` beats `9.0.0`). */
  private fun versionedDirs(parent: File): List<File> {
    val dirs = parent.listFiles { f -> f.isDirectory } ?: return emptyList()
    val key = { f: File ->
      Regex("\\d+").findAll(f.name).map { it.value.toIntOrNull() ?: 0 }.toList()
    }
    return dirs.sortedWith { a, b ->
      val ka = key(a)
      val kb = key(b)
      var result = 0
      for (i in 0 until maxOf(ka.size, kb.size)) {
        result = ka.getOrElse(i) { 0 }.compareTo(kb.getOrElse(i) { 0 })
        if (result != 0) break
      }
      result
    }
  }
}
