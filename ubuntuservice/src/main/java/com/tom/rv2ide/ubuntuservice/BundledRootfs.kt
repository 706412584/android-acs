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
import android.content.res.AssetManager
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File
import java.io.IOException

/**
 * 随 APK 打包的 Ubuntu 运行时（rootfs 压缩包 + 站点资源）的安装与同步。
 *
 * 生成的 Ubuntu 服务工程会把 rootfs 直接放进 `assets/runtime/ubuntu-rootfs.bin`
 * （内容是 gzip 压缩的 tar；用 .bin 避免 AAPT 对 .gz 资源自动解压改名），
 * 首次启动时由这里复制、校验并解压成 proot container，之后的启动直接复用。
 */
object BundledRootfs {

  /** 与生成工程里的 asset 路径保持一致。 */
  private const val ROOTFS_ASSET_PATH = "runtime/ubuntu-rootfs.bin"

  /** 复制出来的临时压缩包文件名（位于 rootfs 目录下）。 */
  private const val ROOTFS_ARCHIVE_NAME = "bundled-rootfs.tar.gz"

  private const val SITE_DIR_NAME = "site"

  private const val BUFFER_SIZE = 64 * 1024

  private val installLock = Any()

  @JvmStatic
  fun isInstalled(context: Context): Boolean = LinuxContainer(context).isRootfsInstalled

  /**
   * 确保 Ubuntu rootfs 已安装。已安装时直接返回容器；否则从 assets 复制内置压缩包、
   * 校验 sha256 后解压安装。整个流程串行执行，避免多个调用方同时解压。
   */
  @JvmStatic
  @JvmOverloads
  fun ensureInstalled(
      context: Context,
      onStatus: (String) -> Unit = {},
  ): LinuxContainer {
    synchronized(installLock) {
      val appContext = context.applicationContext
      val container = LinuxContainer(appContext)

      if (!container.isProotAvailable) {
        val missing = container.missingProotFiles().joinToString("、")
        throw IllegalStateException("proot 组件缺失：$missing")
      }

      if (container.isRootfsInstalled) {
        return container
      }

      onStatus("读取运行时清单…")
      val manifestText =
          try {
            appContext.assets
                .open(RuntimeManifest.ASSET_PATH)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
          } catch (e: IOException) {
            throw IOException(
                "读取运行时清单失败：${RuntimeManifest.ASSET_PATH}（${e.message ?: e.javaClass.simpleName}）",
                e)
          }
      val manifest = RuntimeManifest.parse(manifestText)
      val asset = manifest.assetFor(container.ubuntuAbi)

      val archive = File(container.rootfsDir, ROOTFS_ARCHIVE_NAME)
      try {
        onStatus("复制运行时压缩包…")
        try {
          appContext.assets.open(ROOTFS_ASSET_PATH).use { input ->
            archive.outputStream().buffered(BUFFER_SIZE).use { output ->
              input.copyTo(output, BUFFER_SIZE)
            }
          }
        } catch (e: IOException) {
          throw IOException(
              "复制内置运行时压缩包失败：$ROOTFS_ASSET_PATH（${e.message ?: e.javaClass.simpleName}）",
              e)
        }

        onStatus("校验压缩包…")
        val actual = RootfsInstaller.sha256(archive)
        if (!actual.equals(asset.sha256, ignoreCase = true)) {
          archive.delete()
          throw IOException(
              "内置运行时压缩包 sha256 不一致：期望 ${asset.sha256}，实际 $actual")
        }

        onStatus("解压 Ubuntu 环境…")
        val error =
            RootfsInstaller(container)
                .installFromArchive(
                    archive = archive,
                    aptMirrorHost =
                        RootfsInstaller.hostOf(UbuntuBase.CDIMAGE_MIRRORS.first()),
                ) { onStatus(it) }
        if (error != null) {
          throw IOException("安装内置 Ubuntu 环境失败：$error")
        }
        return container
      } finally {
        archive.delete()
      }
    }
  }

  /**
   * 把 assets 里的站点资源目录递归复制到 `filesDir/site`。
   *
   * 已有的文件会被覆盖，嵌套目录按原结构创建。复制失败或一个文件都没复制出来时抛异常。
   */
  @JvmStatic
  fun syncSite(context: Context, spec: ServiceSpec): File {
    val appContext = context.applicationContext
    val assetDir = spec.siteAssetDir.trim().trim('/')
    if (assetDir.isEmpty()) {
      throw IOException("站点资源目录名无效")
    }
    val siteDir = File(appContext.filesDir, SITE_DIR_NAME)
    if (!siteDir.exists() && !siteDir.mkdirs()) {
      throw IOException("无法创建站点目录：${siteDir.absolutePath}")
    }
    if (!siteDir.isDirectory) {
      throw IOException("站点路径不是目录：${siteDir.absolutePath}")
    }

    val assets = appContext.assets
    val topEntries =
        try {
          assets.list(assetDir)
        } catch (e: IOException) {
          throw IOException("读取内置站点资源目录失败：$assetDir", e)
        }
    if (topEntries.isNullOrEmpty()) {
      throw IOException("找不到内置站点资源目录：$assetDir")
    }

    val copied = copyAssetDir(assets, assetDir, siteDir)
    if (copied <= 0) {
      throw IOException("内置站点资源为空：$assetDir")
    }
    return siteDir
  }

  private fun copyAssetDir(assets: AssetManager, assetPath: String, destDir: File): Int {
    if (!destDir.exists() && !destDir.mkdirs()) {
      throw IOException("无法创建目录：${destDir.absolutePath}")
    }
    if (!destDir.isDirectory) {
      throw IOException("目标路径不是目录：${destDir.absolutePath}")
    }
    val names =
        (try {
          assets.list(assetPath)
        } catch (e: IOException) {
          throw IOException("读取内置资源目录失败：$assetPath", e)
        }) ?: throw IOException("读取内置资源目录失败：$assetPath")
    if (names.isEmpty()) {
      return 0
    }

    var copied = 0
    for (name in names) {
      val childAsset = "$assetPath/$name"
      val destChild = File(destDir, name)
      val children =
          (try {
            assets.list(childAsset)
          } catch (e: IOException) {
            throw IOException("读取内置资源失败：$childAsset", e)
          }) ?: emptyArray<String>()
      if (children.isNotEmpty()) {
        copied += copyAssetDir(assets, childAsset, destChild)
      } else {
        val parent = destChild.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
          throw IOException("无法创建目录：${parent.absolutePath}")
        }
        try {
          assets.open(childAsset).use { input ->
            destChild.outputStream().buffered(BUFFER_SIZE).use { output ->
              input.copyTo(output, BUFFER_SIZE)
            }
          }
        } catch (e: IOException) {
          throw IOException(
              "复制内置资源失败：$childAsset（${e.message ?: e.javaClass.simpleName}）", e)
        }
        copied++
      }
    }
    return copied
  }
}
