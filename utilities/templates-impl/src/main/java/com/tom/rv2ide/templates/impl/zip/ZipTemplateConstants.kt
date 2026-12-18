/*
 *  This file is part of AndroidIDE.
 *
 *  Ported from CodeOnTheGo `templates-impl/.../impl/zip/ZipTemplateConstants.kt`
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

/** File extension (without dot) of a `.cgt` template archive. */
const val TEMPLATE_ARCHIVE_EXTENSION = "cgt"

const val ARCHIVE_JSON = "templates.json"

const val META_FOLDER = "template"
const val META_JSON = "template.json"
const val META_THUMBNAIL = "thumb.png"
const val META_EXTENSION_JAR = "extensions.jar"

const val DEX_OPT_FOLDER = "dex_opt"

const val TEMPLATE_EXTENSION = ".peb"

const val DELIM_PRINT_OPEN = "\${{"
const val DELIM_PRINT_CLOSE = "}}"
const val DELIM_EXECUTE_OPEN = "\${%"
const val DELIM_EXECUTE_CLOSE = "%}"
const val DELIM_COMMENT_OPEN = "\${#"
const val DELIM_COMMENT_CLOSE = "#}"

const val KEY_PACKAGE_NAME = "PACKAGE_NAME"
const val KEY_APP_NAME = "APP_NAME"
const val KEY_CLASS_NAME = "CLASS_NAME"
const val KEY_SAVE_LOCATION = "SAVE_LOCATION"
const val KEY_AGP_VERSION = "AGP_VERSION"
const val KEY_KOTLIN_VERSION = "KOTLIN_VERSION"
const val KEY_GRADLE_VERSION = "GRADLE_VERSION"
const val KEY_LANGUAGE = "LANGUAGE"
const val KEY_COMPILE_SDK = "COMPILE_SDK"
const val KEY_MIN_SDK = "MIN_SDK"
const val KEY_TARGET_SDK = "TARGET_SDK"
const val KEY_JAVA_SOURCE_COMPAT = "JAVA_SOURCE_COMPAT"
const val KEY_JAVA_TARGET_COMPAT = "JAVA_TARGET_COMPAT"
const val KEY_JAVA_TARGET = "JAVA_TARGET"
const val KEY_CGT_PATH = "COGO_CGT_PATH"
const val KEY_CGT_DIRECTORY = "COGO_CGT_DIRECTORY"

/** ACS aliases for the archive path/directory identifiers (see docs/cogo-port/06-templates.md §4.3). */
const val KEY_ACS_CGT_PATH = "ACS_CGT_PATH"
const val KEY_ACS_CGT_DIRECTORY = "ACS_CGT_DIRECTORY"

const val LANGUAGE_KOTLIN = "kotlin"
const val LANGUAGE_JAVA = "java"

const val FILE_EXT_KOTLIN = "kt"
const val FILE_EXT_JAVA = "java"
