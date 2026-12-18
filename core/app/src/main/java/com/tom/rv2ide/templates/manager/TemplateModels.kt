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
package com.tom.rv2ide.templates.manager

import com.tom.rv2ide.templates.ProjectTemplate
import java.io.File

/** `.cgt` 归档来源（06 阶段 2 数据层；对应 CoGo `TemplateProvenance`）。 */
enum class TemplateProvenance {
  /** 用户安装/导入的模板包。 */
  USER,
  /** 插件贡献的模板包（文件名为 `plugin_<pluginId>_*.cgt`）。 */
  PLUGIN,
}

/**
 * 模板管理列表中的一项（一个 `.cgt` 归档，可能包含多个模板）。
 *
 * @property file 归档文件
 * @property name 归档文件名（含 `.cgt`）
 * @property templates 归档内解析出的模板列表
 * @property installed 是否位于已安装目录（false 表示仅在下载目录）
 * @property provenance 来源
 * @property manifestDisplayName `templates.json` 的集合显示名（可选）
 */
data class CgtFileItem(
    val file: File,
    val name: String,
    val templates: List<ProjectTemplate>,
    val installed: Boolean,
    val provenance: TemplateProvenance,
    val manifestDisplayName: String? = null,
)

/** 下载目录中的候选 `.cgt` 文件（06 阶段 2 文件来源）。 */
data class DownloadedFile(
    val file: File,
    val size: Long,
    val lastModified: Long,
)
