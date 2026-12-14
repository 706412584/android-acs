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

import java.io.StringReader
import java.util.Properties

/**
 * 生成的 Ubuntu 服务工程随 APK 打包的运行时清单（`assets/runtime/runtime-manifest.properties`）。
 *
 * 纯 Kotlin，不依赖 Android，可以在 JVM 上直接单测。
 */
data class RuntimeManifest(
    val version: String,
    val ubuntu: String,
    val php: String,
    val assets: Map<String, Asset>,
) {

  /** 某一架构对应的 rootfs 压缩包信息。 */
  data class Asset(val file: String, val sha256: String, val size: Long)

  fun assetFor(abi: String): Asset =
      assets[abi]
          ?: throw IllegalArgumentException(
              "运行时清单缺少架构 $abi 的资源" +
                  if (assets.isEmpty()) "（清单里没有任何架构资源）"
                  else "（可用架构：${assets.keys.sorted().joinToString("、")}）")

  companion object {
    const val ASSET_PATH = "runtime/runtime-manifest.properties"

    /** 与 [com.tom.rv2ide.proot.LinuxContainer.ubuntuAbi] 的取值一致。 */
    private val SUPPORTED_ABIS = listOf("arm64", "armhf")

    fun parse(text: String): RuntimeManifest {
      val props = Properties()
      try {
        props.load(StringReader(text))
      } catch (e: Exception) {
        throw IllegalArgumentException(
            "解析运行时清单失败：${e.message ?: e.javaClass.simpleName}", e)
      }

      val version = props.getProperty("version")?.trim().orEmpty()
      val ubuntu = props.getProperty("ubuntu")?.trim().orEmpty()
      val php = props.getProperty("php")?.trim().orEmpty()

      val assets = LinkedHashMap<String, Asset>()
      for (abi in SUPPORTED_ABIS) {
        val prefix = "asset.$abi."
        val fileKey = "${prefix}file"
        val shaKey = "${prefix}sha256"
        val sizeKey = "${prefix}size"
        val file = props.getProperty(fileKey)?.trim().orEmpty()
        val sha256 = props.getProperty(shaKey)?.trim().orEmpty()
        val sizeText = props.getProperty(sizeKey)?.trim().orEmpty()
        val anyPresent =
            props.containsKey(fileKey) || props.containsKey(shaKey) || props.containsKey(sizeKey)
        if (!anyPresent) {
          continue
        }
        if (file.isEmpty()) {
          throw IllegalArgumentException("运行时清单缺少 $fileKey")
        }
        if (sha256.isEmpty()) {
          throw IllegalArgumentException("运行时清单的 $shaKey 不能为空")
        }
        if (sizeText.isEmpty()) {
          throw IllegalArgumentException("运行时清单缺少 $sizeKey")
        }
        val size =
            sizeText.toLongOrNull()
                ?: throw IllegalArgumentException("运行时清单的 $sizeKey 不是有效整数：$sizeText")
        if (size <= 0) {
          throw IllegalArgumentException("运行时清单的 $sizeKey 必须大于 0：$size")
        }
        assets[abi] = Asset(file = file, sha256 = sha256, size = size)
      }
      if (assets.isEmpty()) {
        throw IllegalArgumentException("运行时清单缺少任何架构的 rootfs 资源（arm64 / armhf）")
      }

      return RuntimeManifest(version = version, ubuntu = ubuntu, php = php, assets = assets)
    }
  }
}
