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
package com.tom.rv2ide.plugins.repository

import java.io.File
import org.appdevforall.codeonthego.plugins.PluginInfo
import org.appdevforall.codeonthego.plugins.PluginMetadata

/** 插件数据操作契约（移植自 CoGo 的 `PluginRepository`）。 */
interface PluginRepository {
  suspend fun getAllPlugins(): Result<List<PluginInfo>>

  suspend fun enablePlugin(pluginId: String): Result<Boolean>

  suspend fun disablePlugin(pluginId: String): Result<Boolean>

  suspend fun uninstallPlugin(pluginId: String): Result<Boolean>

  suspend fun getPluginMetadataFromFile(pluginFile: File): Result<PluginMetadata>

  suspend fun haveMatchingSignatures(
      incomingFile: File,
      existingPluginId: String,
  ): Result<Boolean>

  suspend fun installPluginFromFile(pluginFile: File): Result<Unit>

  suspend fun reloadPlugins(): Result<Unit>

  fun isPluginManagerAvailable(): Boolean
}
