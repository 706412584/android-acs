/*
 *  This file is part of AndroidIDE.
 *
 *  Ported from CodeOnTheGo `templates-impl/.../impl/zip/ZipJson.kt`
 *  (GPL-3.0, original copyright the AndroidIDE/CodeOnTheGo authors).
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl.zip

data class TemplatesIndex(
    val templates: List<TemplateRef>,
    val displayName: String? = null,
)

data class TemplateRef(
    val path: String,
    val experimental: Boolean = false,
)

data class TemplateJson(
    val name: String,
    val description: String?,
    val version: String?,
    val tooltipTag: String = "",
    val defaultSaveLocation: String? = null,
    val defaultAppName: String? = null,
    val parameters: ParametersJson? = null,
    val system: SystemParametersJson? = null,
)

data class ParametersJson(
    val required: RequiredParametersJson? = null,
    val optional: OptionalParametersJson? = null,
    val user: UserParametersJson? = null,
)

data class RequiredParametersJson(
    val appName: IdentifierJson,
    val packageName: IdentifierJson? = null,
    val saveLocation: IdentifierJson,
)

data class OptionalParametersJson(
    val language: IdentifierJson? = null,
    val minsdk: IdentifierJson? = null,
)

data class SystemParametersJson(
    val agpVersion: IdentifierJson,
    val kotlinVersion: IdentifierJson,
    val gradleVersion: IdentifierJson,
    val compileSdk: IdentifierJson,
    val targetSdk: IdentifierJson,
    val javaSourceCompat: IdentifierJson,
    val javaTargetCompat: IdentifierJson,
    val javaTarget: IdentifierJson,
)

data class IdentifierJson(
    val identifier: String,
)

data class UserParametersJson(
    val text: List<TextParameterJson> = emptyList(),
    val checkbox: List<CheckboxParameterJson> = emptyList(),
)

data class TextParameterJson(
    val label: String,
    val identifier: String,
    val default: String? = null,
)

data class CheckboxParameterJson(
    val label: String,
    val identifier: String,
    val default: Boolean? = null,
)
