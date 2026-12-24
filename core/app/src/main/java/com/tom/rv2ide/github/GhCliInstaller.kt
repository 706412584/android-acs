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
package com.tom.rv2ide.github

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.tom.rv2ide.utils.GhCliPaths
import com.tom.rv2ide.utils.ReleaseAssets
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * 按需下载并安装 GitHub CLI（`gh`）官方静态二进制（方案 B，不随 APK 打包）。
 *
 * <p>只解压缩包里的 `bin/gh` 与 `LICENSE`（跳过 240 多个 man page）；下载走
 * [ReleaseAssets]（GitHub → Gitee → gh-proxy，按渠道排序 + sha256 校验），解到版本临时目录
 * 后整体改名落位，失败不破坏已安装版本。
 *
 * <p>gh 只能在 proot Ubuntu（glibc）里运行；是否已安装 Ubuntu 由调用方检查（AI 工具 / 工具
 * 管理页的 Ubuntu 菜单）。终端与专用工具通过单文件绑定把它挂到容器的 `/usr/local/bin/gh`。
 */
object GhCliInstaller {
  private val lock = Any()

  private fun filesDir(context: Context): File = (context.applicationContext ?: context).filesDir

  /** 按进程位数选资产：64 位进程用 arm64，32 位进程（v7a 包 / armhf rootfs）用 armv6。 */
  @JvmStatic
  fun assetForProcess(is64Bit: Boolean): ReleaseAssets.Asset = if (is64Bit) ReleaseAssets.GH_CLI_ARM64 else ReleaseAssets.GH_CLI_ARMV6

  @JvmStatic fun isInstalled(context: Context): Boolean = GhCliPaths.isInstalled(filesDir(context))

  @JvmStatic fun binary(context: Context): File = GhCliPaths.binary(filesDir(context))

  /** 删除已安装的 gh（只删 `filesDir/gh` 这一份按需安装的副本）。 */
  @JvmStatic
  fun uninstall(context: Context) {
    synchronized(lock) { File(filesDir(context), GhCliPaths.DIR_NAME).deleteRecursively() }
  }

  /**
   * 确保 gh 已安装并返回可执行文件；已安装时直接返回（不联网）。
   *
   * @param onOutput 下载/解包的进度日志（工具管理页与 AI 进度提示使用）
   * @param cancelled 取消信号（下载循环据此中止）
   * @throws IOException 所有源失败、校验失败、解包或落位失败（此时已安装的旧版本保持不变）
   */
  @JvmStatic
  @Throws(IOException::class)
  fun ensure(
    context: Context,
    onOutput: (String) -> Unit = {},
    cancelled: () -> Boolean = { false },
  ): File {
    val app = context.applicationContext ?: context
    val filesDir = app.filesDir
    GhCliPaths.bindingHost(filesDir)?.let { return File(it) }
    synchronized(lock) {
      GhCliPaths.bindingHost(filesDir)?.let { return File(it) }
      val asset = assetForProcess(android.os.Process.is64Bit())
      val abi = if (asset === ReleaseAssets.GH_CLI_ARM64) "arm64" else "armv6"
      onOutput("下载 GitHub CLI ${GhCliPaths.VERSION}（$abi，约 13 MB）…")
      val workDir = File(app.cacheDir, "gh-download").apply { mkdirs() }
      val archive =
        ReleaseAssets.download(
          asset,
          workDir,
          progressLogger(onOutput),
          { cancelled() },
        )
      try {
        val root = File(filesDir, GhCliPaths.DIR_NAME).apply { mkdirs() }
        val staging = File(root, "${GhCliPaths.VERSION}.tmp-${System.nanoTime()}").apply { mkdirs() }
        try {
          onOutput("解包 GitHub CLI…")
          extractInto(archive, staging)
          val target = GhCliPaths.installDir(filesDir)
          // 只在同目录内重命名：目标已存在时先删（极端情况：上次中断留下的半成品）。
          if (target.exists() && !target.deleteRecursively()) {
            throw IOException("无法替换旧的 gh 安装目录")
          }
          if (!staging.renameTo(target)) {
            throw IOException("无法落位 gh 安装目录")
          }
        } finally {
          staging.deleteRecursively()
        }
        // 只保留当前版本目录，避免升级残留。
        root.listFiles()?.forEach { child ->
          if (child.isDirectory && child.name != GhCliPaths.VERSION) child.deleteRecursively()
        }
        val installed = GhCliPaths.binary(filesDir)
        if (!installed.isFile || installed.length() == 0L) {
          throw IOException("解包后未找到 gh")
        }
        onOutput("GitHub CLI 已安装：${installed.absolutePath}")
        return installed
      } finally {
        archive.delete()
        workDir.deleteRecursively()
      }
    }
  }

  private fun progressLogger(onOutput: (String) -> Unit): ReleaseAssets.Progress =
    object : ReleaseAssets.Progress {
      private var lastReportAt = 0L
      private var lastPercent = -1

      override fun onProgress(
        read: Long,
        total: Long,
      ) {
        if (total <= 0) return
        val percent = ((read * 100) / total).toInt().coerceIn(0, 100)
        val now = System.currentTimeMillis()
        if (percent != lastPercent && (percent == 100 || now - lastReportAt >= 2_000)) {
          lastPercent = percent
          lastReportAt = now
          onOutput("已下载 $percent%")
        }
      }

      override fun onSource(
        host: String,
        fileName: String,
        total: Long,
        connectMs: Long,
      ) {
        val size = if (total > 0) "（${total / (1024 * 1024)} MB）" else ""
        onOutput("从 $host 下载$fileName$size")
      }
    }

  /**
   * 从官方 tar.gz 里只解出 `bin/gh` 与 `LICENSE` 到 [targetDir]（JVM 测试直接调用）。
   *
   * <p>只写固定文件名，不按归档路径落盘 —— 不信任输入也不会有路径穿越；man page 等
   * 其余内容不落盘（省约 240 个文件）。可执行位必须显式设置（tar 里的 mode 保留）。
   */
  @VisibleForTesting
  @JvmStatic
  @Throws(IOException::class)
  internal fun extractInto(
    archive: File,
    targetDir: File,
  ) {
    if (!targetDir.isDirectory && !targetDir.mkdirs()) {
      throw IOException("无法创建解包目录 $targetDir")
    }
    var gotBinary = false
    try {
      TarArchiveInputStream(GZIPInputStream(FileInputStream(archive))).use { tar ->
        var entry = tar.nextTarEntry
        while (entry != null) {
          if (entry.isFile) {
            val name = entry.name.removePrefix("./")
            when {
              name == "bin/gh" || name.endsWith("/bin/gh") -> {
                FileOutputStream(File(targetDir, "gh")).use { out -> tar.copyTo(out) }
                gotBinary = true
              }

              name == "LICENSE" || name.endsWith("/LICENSE") -> {
                FileOutputStream(File(targetDir, "LICENSE")).use { out -> tar.copyTo(out) }
              }
            }
          }
          entry = tar.nextTarEntry
        }
      }
    } catch (e: IOException) {
      throw e
    } catch (e: Exception) {
      throw IOException("解包 gh 失败：${e.message ?: e.javaClass.simpleName}", e)
    }
    val binary = File(targetDir, "gh")
    if (!gotBinary || !binary.isFile || binary.length() == 0L) {
      throw IOException("gh 压缩包里缺少 bin/gh")
    }
    if (!binary.setExecutable(true, false)) {
      throw IOException("无法设置 gh 的可执行权限")
    }
  }
}
