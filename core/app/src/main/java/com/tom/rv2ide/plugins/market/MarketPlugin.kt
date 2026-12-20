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
package com.tom.rv2ide.plugins.market

import java.util.Locale

/**
 * 市场里的一个插件条目。
 *
 * <p>与插件包内的 `plugin.json` 刻意分开：市场条目只描述「哪里能下载、下了怎么校验」；
 * 权限与安装步骤等真相仍以包内清单为准。
 */
data class MarketPlugin(
  val id: String,
  val name: String,
  val description: String = "",
  val nameZh: String = "",
  val descriptionZh: String = "",
  val version: String = "",
  val publisher: String = "",
  val category: String = "",
  val homepage: String = "",
  val architectures: List<String> = emptyList(),
  val permissions: List<String> = emptyList(),
  val downloadUrl: String = "",
  val sha256: String = "",
  val sizeBytes: Long = 0L,
  val minAppVersionCode: Long = 0L,
  val trust: TrustLevel = TrustLevel.COMMUNITY,
  val updatedAt: String = "",
) {
  /** 中文环境下优先条目里的 `nameZh`，未提供时回退到 `name`。 */
  fun localizedName(language: String): String =
    if (language.startsWith("zh", ignoreCase = true)) nameZh.ifBlank { name } else name

  /** 中文环境下优先条目里的 `descriptionZh`，未提供时回退到 `description`。 */
  fun localizedDescription(language: String): String =
    if (language.startsWith("zh", ignoreCase = true)) {
      descriptionZh.ifBlank { description }
    } else {
      description
    }

  /** 包文件名；官方条目的下载走 [PluginMarket] 的多源，其他条目直接用它。 */
  val fileName: String
    get() = downloadUrl.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "$id.cgp"

  /** 是否是本仓库发布的官方插件（下载走 MirrorSources 的三源）。 */
  val official: Boolean
    get() =
      downloadUrl.startsWith("https://github.com/706412584/android-acs/") ||
        downloadUrl.startsWith("https://github.com/706412584/android-acs-plugins/")

  val updatedLabel: String
    get() = updatedAt.take(10).takeIf { it.length == 10 } ?: ""

  val sizeLabel: String
    get() =
      when {
        sizeBytes <= 0 -> ""
        sizeBytes < 1024 -> "$sizeBytes B"
        sizeBytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / 1024.0 / 1024)
      }

  /** 是否声明支持当前设备的 ABI；清单留空表示不限。 */
  fun supports(abis: List<String>): Boolean {
    if (architectures.isEmpty()) return true
    val normalized = architectures.map { it.lowercase().replace("_", "").replace("-", "") }
    return abis.any { abi ->
      val value = abi.lowercase().replace("_", "").replace("-", "")
      normalized.any { it == value || it.contains(value) || value.contains(it) }
    }
  }
}

/**
 * 信任级别。
 *
 * - [VERIFIED]：维护者审核过并在 `verified-plugins.txt` 签发
 * - [COMMUNITY]：通过自动校验的社区投稿，未人工审核
 * - [DISPUTED]：被举报/确认有问题，界面上红字警告并禁止安装
 */
enum class TrustLevel {
  VERIFIED,
  COMMUNITY,
  DISPUTED;

  companion object {
    fun parse(raw: String?): TrustLevel =
      when (raw?.trim()?.lowercase()) {
        "verified" -> VERIFIED
        "disputed" -> DISPUTED
        else -> COMMUNITY
      }
  }
}