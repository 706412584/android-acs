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
import androidx.core.content.pm.PackageInfoCompat
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.slf4j.LoggerFactory

/**
 * Stages the quick-build runtime AAR and daemon under `<ANDROIDIDE_HOME>/quickbuild/`.
 *
 * <p>Ported from CodeOnTheGo `QuickBuildArtifactStager`. ACS ships the daemon's full runtime
 * classpath inside `quickbuild-daemon.zip` (阶段 1 方案 A，无设备 Gradle 发行版链接), so the
 * upstream `linkDistJars` step is intentionally absent. The daemon is re-staged only when the APK
 * was reinstalled, which skips the extraction per provision and keeps the wipe away from a live
 * daemon.
 */
object QuickBuildArtifactStager {
  private val log = LoggerFactory.getLogger("QB-ArtifactStager")

  private const val ASSET_RUNTIME_AAR = "data/common/quickbuild-runtime.aar"
  private const val ASSET_DAEMON_ZIP = "data/common/quickbuild-daemon.zip"
  private const val ASSET_PLUGIN_JAR = "data/common/acs-quickbuild-plugin.jar"

  /** Written last, after a complete extraction, so a crash mid-extract leaves no stamp. */
  internal const val DAEMON_STAMP_FILE = ".staged-for-install"

  /** @throws IOException when an asset is missing or extraction fails. */
  @Throws(IOException::class)
  fun stage(
      context: Context,
      paths: EnvironmentQuickBuildPaths,
  ) {
    stageRuntimeAar(context, paths.runtimeAar)
    stagePlugin(context, paths)
    stageDaemonIfNeeded(installStamp(context), paths.daemonDir, paths.daemonJar) {
      context.assets.open(ASSET_DAEMON_ZIP).buffered()
    }
  }

  /**
   * Identity of the installed APK. lastUpdateTime, unlike a version constant, moves on every
   * reinstall.
   */
  private fun installStamp(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return "${PackageInfoCompat.getLongVersionCode(info)}:${info.lastUpdateTime}"
  }

  /** Stages the bundled Quick Build Gradle plugin jar and writes the init script embedding it. */
  private fun stagePlugin(
      context: Context,
      paths: EnvironmentQuickBuildPaths,
  ) {
    val target = paths.pluginJar
    target.parentFile?.let(Environment::mkdirIfNotExits)
    context.assets.open(ASSET_PLUGIN_JAR).use { input ->
      target.outputStream().use { input.copyTo(it) }
    }
    paths.initScript.parentFile?.let(Environment::mkdirIfNotExits)
    paths.initScript.writeText(quickBuildInitScript(target))
    log.info("Staged quick-build plugin jar at {} and init script at {}", target, paths.initScript)
  }

  /** Per-build init script: adds the bundled plugin jar to buildscript classpaths and applies it. */
  internal fun quickBuildInitScript(pluginJar: File): String {
    val escaped = pluginJar.absolutePath.replace("\\", "\\\\").replace("'", "\\'")
    return """
      // 02 Quick Build: per-build init script (only passed to Quick Build proxy-app builds).
      // Adds the IDE's bundled plugin jar to buildscript classpaths, then applies
      // QuickBuildPlugin to Android application projects when -Pacs.quickbuild.enabled=true.
      def quickBuildPluginJar = new File('$escaped')
      gradle.beforeProject { p ->
          p.buildscript.dependencies.add('classpath', p.files(quickBuildPluginJar))
      }
      gradle.projectsLoaded { g ->
          g.rootProject.allprojects { p ->
              p.afterEvaluate {
                  if (p.plugins.hasPlugin('com.android.application') &&
                          p.findProperty('acs.quickbuild.enabled') == 'true') {
                      def clazz = p.buildscript.classLoader.loadClass(
                          'com.tom.rv2ide.gradle.QuickBuildPlugin')
                      p.pluginManager.apply(clazz)
                  }
              }
          }
      }
    """.trimIndent() + "\n"
  }

  private fun stageRuntimeAar(
      context: Context,
      target: File,
  ) {
    target.parentFile?.let(Environment::mkdirIfNotExits)
    context.assets.open(ASSET_RUNTIME_AAR).use { input ->
      target.outputStream().use { input.copyTo(it) }
    }
    log.info("Staged quick-build runtime AAR at {}", target)
  }

  /**
   * Wipes and re-extracts [daemonDir] unless it already holds a complete extraction for
   * [installStamp]: the stamp matches and [daemonJar] is present.
   *
   * @return whether an extraction ran.
   */
  @Throws(IOException::class)
  internal fun stageDaemonIfNeeded(
      installStamp: String,
      daemonDir: File,
      daemonJar: File,
      openZip: () -> InputStream,
  ): Boolean {
    val stamp = File(daemonDir, DAEMON_STAMP_FILE)
    if (daemonJar.isFile && stamp.isFile && stamp.readText() == installStamp) {
      log.info("Daemon already staged for this install at {}", daemonDir)
      return false
    }
    if (daemonDir.exists()) {
      daemonDir.deleteRecursively()
    }
    Environment.mkdirIfNotExits(daemonDir)

    val count = extractDaemonZip(openZip(), daemonDir)
    stamp.writeText(installStamp)
    log.info("Staged {} daemon files into {}", count, daemonDir)
    return true
  }

  /**
   * Unpacks the daemon zip from [input] into [daemonDir].
   *
   * @return the number of files extracted.
   * @throws IOException on a zip entry escaping [daemonDir].
   * @throws FileNotFoundException when the zip contains no files.
   */
  @Throws(IOException::class)
  internal fun extractDaemonZip(
      input: InputStream,
      daemonDir: File,
  ): Int {
    val canonicalRoot = daemonDir.canonicalFile
    ZipInputStream(input).use { zip ->
      var entry = zip.nextEntry
      var count = 0
      while (entry != null) {
        val out = File(daemonDir, entry.name)
        // zip-slip guard: never write outside the daemon dir
        if (!out.canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
          throw IOException("Refusing zip entry escaping daemon dir: ${entry.name}")
        }
        if (entry.isDirectory) {
          Environment.mkdirIfNotExits(out)
        } else {
          out.parentFile?.let(Environment::mkdirIfNotExits)
          out.outputStream().use { zip.copyTo(it) }
          count++
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
      if (count == 0) {
        throw FileNotFoundException("Daemon zip contained no files")
      }
      return count
    }
  }
}
