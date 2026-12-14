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

package com.tom.rv2ide.templates.android

import android.content.Context
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Ubuntu 服务 App 模板使用的运行时包（带 PHP 的 Ubuntu rootfs）管理。
 *
 * <p>包放在 GitHub 主仓库与 Gitee 专用仓库的同名 Release tag [TAG] 下，下载顺序统一交给
 * [MirrorSources]。下载后的文件按 [Pack.sha256] 校验并缓存到应用私有目录，再按 ABI
 * 复制进生成工程：arm64 放 `app/src/arm64/assets/runtime/`，armhf 放
 * `app/src/v7a/assets/runtime/`，同时写出主源集共享的运行时清单。
 */
object UbuntuServiceRuntimePacks {

  const val TAG = "ubuntu-service-runtime-v1"
  const val GITEE_REPO = "android-acs-ubuntu"
  const val ASSET_ARM64 = "ubuntu-service-php-26.04-arm64.tar.gz"
  const val ASSET_ARMHF = "ubuntu-service-php-26.04-armhf.tar.gz"
  const val UBUNTU_VERSION = "26.04.1"
  const val PHP_VERSION = "8.5.4"

  data class Pack(
      val abi: String,
      val fileName: String,
      val sha256: String,
      val size: Long,
  )

  // 由 tools/ubuntu-service-runtime/build-runtime.sh 生成的包；更新镜像/组件后需同步
  // 修改这里的 sha256、大小与 PHP_VERSION。
  val ARM64_PACK =
      Pack(
          abi = "arm64",
          fileName = ASSET_ARM64,
          sha256 = "77c6a1d89c9cb6ea4ced1304100e464296dab2ee8b1278d4aa12b20e47d5930c",
          size = 41143465L,
      )

  val ARMHF_PACK =
      Pack(
          abi = "armhf",
          fileName = ASSET_ARMHF,
          sha256 = "2d7ab81f0b4643f5ee897965c009fd65b489ed48fa6508084ffe4f8847b78bcb",
          size = 38301433L,
      )

  /** ABI 到运行时包的映射，顺序固定为 arm64、armhf。 */
  fun packs(): Map<String, Pack> = linkedMapOf("arm64" to ARM64_PACK, "armhf" to ARMHF_PACK)

  /**
   * 生成 `runtime-manifest.properties` 的文本内容。
   *
   * 输出按键的 ABI 自然排序，保证相同输入总是得到逐字相同的清单；[RuntimeManifest]
   * 按 `version` / `ubuntu` / `php` 以及 `asset.<abi>.*` 键解析。
   */
  fun manifestProperties(
      packs: Map<String, Pack> = UbuntuServiceRuntimePacks.packs(),
      ubuntuVersion: String = UBUNTU_VERSION,
      phpVersion: String = PHP_VERSION,
  ): String = buildString {
    append("version=").append(TAG).append('\n')
    append("ubuntu=").append(ubuntuVersion).append('\n')
    append("php=").append(phpVersion).append('\n')
    for ((abi, pack) in packs.entries.sortedBy { it.key }) {
      append("asset.").append(abi).append(".file=").append(pack.fileName).append('\n')
      append("asset.").append(abi).append(".sha256=").append(pack.sha256).append('\n')
      append("asset.").append(abi).append(".size=").append(pack.size).append('\n')
    }
  }

  /** 运行时包缓存目录：`filesDir/ubuntu-service-runtime-cache/<TAG>`。 */
  fun cacheDir(context: Context): File =
      File(context.filesDir, "ubuntu-service-runtime-cache/$TAG")

  /**
   * 确保指定 ABI 的运行时包已下载、校验并缓存，返回缓存文件。
   *
   * 已有缓存且校验通过时直接复用；缓存损坏则删除重下。下载失败、大小或 sha256
   * 不一致都会删除临时文件并抛出 [IOException]。
   */
  fun ensurePack(context: Context, abi: String, onOutput: (String) -> Unit = {}): File {
    val pack =
        packs()[abi]
            ?: throw IllegalArgumentException(
                "不支持的 Ubuntu 服务运行时架构：$abi（支持：${packs().keys.joinToString("、")}）",
            )
    val dir = cacheDir(context)
    if (!dir.exists() && !dir.mkdirs()) {
      throw IOException("无法创建运行时缓存目录：${dir.absolutePath}")
    }
    if (!dir.isDirectory) {
      throw IOException("运行时缓存路径不是目录：${dir.absolutePath}")
    }

    val cacheFile = File(dir, pack.fileName)
    if (cacheFile.isFile && verifyFile(cacheFile, pack)) {
      onOutput("[runtime] 使用已缓存的运行时包：${pack.fileName}")
      return cacheFile
    }
    if (cacheFile.exists() && !cacheFile.delete()) {
      throw IOException("无法删除无效的运行时缓存：${cacheFile.absolutePath}")
    }

    val tempFile = File(dir, "${pack.fileName}.part")
    tempFile.delete()
    val urls =
        MirrorSources.candidates(
            TAG,
            pack.fileName,
            MirrorSources.giteeReleaseBase(GITEE_REPO),
        )
    val downloaded = MirrorSources.download(urls, tempFile, "Ubuntu服务运行时", onOutput)
    if (!downloaded) {
      tempFile.delete()
      throw IOException("下载 Ubuntu 服务运行时失败：${pack.fileName}（所有来源均不可用）")
    }

    try {
      val actual = sha256(tempFile)
      if (!actual.equals(pack.sha256.trim(), ignoreCase = true)) {
        throw IOException(
            "Ubuntu 服务运行时 sha256 不一致：${pack.fileName}" +
                "（期望 ${pack.sha256}，实际 $actual）",
        )
      }
      if (pack.size > 0L && tempFile.length() != pack.size) {
        throw IOException(
            "Ubuntu 服务运行时大小不一致：${pack.fileName}" +
                "（期望 ${pack.size} 字节，实际 ${tempFile.length()} 字节）",
        )
      }

      if (!tempFile.renameTo(cacheFile)) {
        try {
          tempFile.copyTo(cacheFile, overwrite = true)
          tempFile.delete()
        } catch (e: Exception) {
          throw IOException(
              "无法保存运行时包：${cacheFile.absolutePath}（${e.message ?: e.javaClass.simpleName}）",
              e,
          )
        }
      }
      if (!verifyFile(cacheFile, pack)) {
        throw IOException("保存后的运行时包校验失败：${cacheFile.absolutePath}")
      }
      onOutput("[runtime] 运行时包已就绪：${pack.fileName}")
      return cacheFile
    } catch (e: Exception) {
      tempFile.delete()
      cacheFile.delete()
      if (e is IOException) {
        throw e
      }
      throw IOException(
          "处理运行时包失败：${pack.fileName}（${e.message ?: e.javaClass.simpleName}）",
          e,
      )
    }
  }

  /** 确保 arm64 与 armhf 两个运行时包都已就绪，按固定顺序返回。 */
  fun ensureAllPacks(context: Context, onOutput: (String) -> Unit = {}): Map<String, File> {
    val result = linkedMapOf<String, File>()
    for (abi in packs().keys) {
      result[abi] = ensurePack(context, abi, onOutput)
    }
    return result
  }

  /**
   * 把两个 ABI 的运行时包复制进生成工程，并写出共享的运行时清单。
   *
   * - arm64：`app/src/arm64/assets/runtime/ubuntu-rootfs.bin`
   * - armhf：`app/src/v7a/assets/runtime/ubuntu-rootfs.bin`
   *   （.bin 内容是 gzip tar；不用 .gz 以免 AAPT 自动解压并改名）
   * - 清单：`app/src/main/assets/runtime/runtime-manifest.properties`
   */
  fun copyPacksIntoProject(
      context: Context,
      projectRoot: File,
      onOutput: (String) -> Unit = {},
  ) {
    if (!projectRoot.isDirectory && !projectRoot.mkdirs()) {
      throw IOException("无法创建工程目录：${projectRoot.absolutePath}")
    }
    val files = ensureAllPacks(context, onOutput)

    val targets =
        listOf(
            "arm64" to
                File(projectRoot, "app/src/arm64/assets/runtime/ubuntu-rootfs.bin"),
            "armhf" to
                File(projectRoot, "app/src/v7a/assets/runtime/ubuntu-rootfs.bin"),
        )
    for ((abi, dest) in targets) {
      val source = files[abi] ?: throw IOException("缺少 $abi 的运行时包")
      copyFile(source, dest, abi, onOutput)
    }

    val manifestFile =
        File(projectRoot, "app/src/main/assets/runtime/runtime-manifest.properties")
    try {
      val parent = manifestFile.parentFile
      if (parent != null && !parent.exists() && !parent.mkdirs()) {
        throw IOException("无法创建运行时清单目录：${parent.absolutePath}")
      }
      if (parent != null && !parent.isDirectory) {
        throw IOException("运行时清单路径不是目录：${parent.absolutePath}")
      }
      manifestFile.writeText(manifestProperties(), Charsets.UTF_8)
      onOutput("[runtime] 已写入运行时清单：${manifestFile.absolutePath}")
    } catch (e: IOException) {
      throw e
    } catch (e: Exception) {
      throw IOException(
          "写入运行时清单失败：${manifestFile.absolutePath}（${e.message ?: e.javaClass.simpleName}）",
          e,
      )
    }
  }

  /** 校验已下载文件：存在、大小（若 [Pack.size] > 0）与 sha256 都匹配。 */
  internal fun verifyFile(file: File, pack: Pack): Boolean {
    if (!file.isFile) {
      return false
    }
    if (pack.size > 0L && file.length() != pack.size) {
      return false
    }
    if (pack.sha256.isBlank()) {
      return false
    }
    val actual = runCatching { sha256(file) }.getOrNull() ?: return false
    return actual.equals(pack.sha256.trim(), ignoreCase = true)
  }

  /** 计算文件 sha256（小写十六进制），64KB 缓冲流式读取。 */
  internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered(BUFFER_SIZE).use { input ->
      val buffer = ByteArray(BUFFER_SIZE)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) {
          break
        }
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
  }

  private fun copyFile(source: File, dest: File, abi: String, onOutput: (String) -> Unit) {
    if (!source.isFile) {
      throw IOException("运行时包不存在：${source.absolutePath}")
    }
    val parent = dest.parentFile
    if (parent != null) {
      if (!parent.exists() && !parent.mkdirs()) {
        throw IOException("无法创建运行时包目录：${parent.absolutePath}")
      }
      if (!parent.isDirectory) {
        throw IOException("运行时包路径不是目录：${parent.absolutePath}")
      }
    }
    if (dest.isDirectory) {
      throw IOException("运行时包目标路径是目录：${dest.absolutePath}")
    }
    try {
      source.inputStream().buffered(BUFFER_SIZE).use { input ->
        dest.outputStream().buffered(BUFFER_SIZE).use { output ->
          val buffer = ByteArray(BUFFER_SIZE)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) {
              break
            }
            output.write(buffer, 0, read)
          }
        }
      }
      if (dest.length() != source.length()) {
        throw IOException(
            "复制运行时包不完整：${source.absolutePath} -> ${dest.absolutePath}" +
                "（源 ${source.length()} 字节，目标 ${dest.length()} 字节）",
        )
      }
      onOutput("[runtime] 已复制 $abi 运行时包：${dest.absolutePath}")
    } catch (e: Exception) {
      dest.delete()
      if (e is IOException) {
        throw e
      }
      throw IOException(
          "复制 $abi 运行时包失败：${source.absolutePath} -> ${dest.absolutePath}" +
              "（${e.message ?: e.javaClass.simpleName}）",
          e,
      )
    }
  }

  private const val BUFFER_SIZE = 64 * 1024
}

typealias Pack = UbuntuServiceRuntimePacks.Pack
