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

import com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogEntry
import com.tom.rv2ide.templates.cgt.catalog.TemplateDescriptor

/** 模板卡片的展示名/版本格式（与 CoGo `CgtFileItem.kt` 同口径，纯函数便于单测）。 */
internal fun archiveDisplayName(fileName: String): String = if (fileName.endsWith(".cgt", ignoreCase = true)) fileName.dropLast(4) else fileName

internal fun effectiveDisplayNameOf(
  manifestDisplayName: String?,
  templateNames: List<String>,
  fileName: String,
): String =
  manifestDisplayName?.takeIf { it.isNotBlank() }
    ?: templateNames.firstOrNull { it.isNotBlank() }
    ?: archiveDisplayName(fileName)

internal val CgtFileItem.displayName: String
  get() = archiveDisplayName(name)

internal val CgtFileItem.effectiveDisplayName: String
  get() =
    effectiveDisplayNameOf(
      manifestDisplayName,
      templates.map { it.templateNameStr },
      name,
    )

internal fun versionLabel(version: String?): String {
  if (version.isNullOrBlank()) return ""
  val segments = version.split('.')
  return if (segments.size > 3) {
    "v${segments.take(3).joinToString(".")}..."
  } else {
    "v$version"
  }
}

internal fun CgtFileItem.matchesCatalogEntry(entry: TemplateCatalogEntry): Boolean {
  val entryBase = archiveDisplayName(entry.fileName)
  if (file.name.equals(entry.fileName, ignoreCase = true)) return true
  if (file.nameWithoutExtension.equals(entryBase, ignoreCase = true)) return true
  if (effectiveDisplayName.equals(entry.name, ignoreCase = true)) return true
  return templates.any { it.templateNameStr.equals(entry.name, ignoreCase = true) }
}

internal fun TemplateDescriptor.detailText(unnamed: String): String =
  listOfNotNull(
    name.takeIf { it.isNotBlank() } ?: unnamed,
    version?.takeIf { it.isNotBlank() }?.let(::versionLabel),
    description?.takeIf { it.isNotBlank() },
  ).joinToString("\n")
