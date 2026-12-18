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

import android.util.Log
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.adfa.constants.PLUGIN_ARCHIVE_EXTENSION
import org.appdevforall.codeonthego.plugins.PluginInfo
import org.appdevforall.codeonthego.plugins.PluginMetadata
import org.appdevforall.codeonthego.plugins.manager.core.PluginBuildFiles
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.appdevforall.codeonthego.plugins.manager.loaders.toPluginMetadata

/**
 * 插件数据操作实现（移植自 CoGo 的 `PluginRepositoryImpl`，去掉 Koin，改用 provider）。
 */
class PluginRepositoryImpl(
    private val pluginManagerProvider: () -> PluginManager?,
    private val pluginsDir: File,
) : PluginRepository {

  private companion object {
    private const val TAG = "PluginRepository"
  }

  private val pluginManager: PluginManager?
    get() = pluginManagerProvider()

  override suspend fun getAllPlugins(): Result<List<PluginInfo>> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          manager.getAllPlugins()
        }.onFailure { exception -> Log.e(TAG, "Failed to get all plugins", exception) }
      }

  override suspend fun enablePlugin(pluginId: String): Result<Boolean> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          manager.enablePlugin(pluginId)
        }.onFailure { exception -> Log.e(TAG, "Failed to enable plugin: $pluginId", exception) }
      }

  override suspend fun disablePlugin(pluginId: String): Result<Boolean> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          manager.disablePlugin(pluginId)
        }.onFailure { exception -> Log.e(TAG, "Failed to disable plugin: $pluginId", exception) }
      }

  override suspend fun uninstallPlugin(pluginId: String): Result<Boolean> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          Log.d(TAG, "Uninstalling plugin: $pluginId")
          manager.whileNotLoading { manager.uninstallPlugin(pluginId) }
        }.onFailure { exception -> Log.e(TAG, "Failed to uninstall plugin: $pluginId", exception) }
      }

  override suspend fun getPluginMetadataFromFile(pluginFile: File): Result<PluginMetadata> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          manager.getPluginMetadataOnly(pluginFile).getOrThrow().toPluginMetadata()
        }
      }

  override suspend fun haveMatchingSignatures(
      incomingFile: File,
      existingPluginId: String,
  ): Result<Boolean> =
      withContext(Dispatchers.IO) {
        runCatching {
          pluginManager?.haveMatchingSignatures(incomingFile, existingPluginId)
              ?: throw IllegalStateException("Plugin system not available")
        }
      }

  override suspend fun installPluginFromFile(pluginFile: File): Result<Unit> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")

          val validationResult = manager.getPluginValidation(pluginFile)
          if (validationResult.isFailure) {
            pluginFile.delete()
            throw validationResult.exceptionOrNull() ?: Exception("Failed to read plugin metadata")
          }

          val validation = validationResult.getOrNull()!!
          val metadata = validation.manifest
          val pluginId = metadata.id

          if (validation.isDebug) {
            val missing =
                listOfNotNull(
                        "icon_day".takeIf { metadata.iconDay == null || !validation.iconDayEntryExists },
                        "icon_night".takeIf { metadata.iconNight == null || !validation.iconNightEntryExists },
                    )
                    .joinToString(" and ") { "\"$it\"" }
            if (missing.isNotEmpty()) {
              pluginFile.delete()
              throw IllegalArgumentException(
                  "[$pluginId] Missing $missing for debug plugin. Debug plugins must declare and ship both icon_day and icon_night assets.")
            }
          }

          val fileExtension =
              if (pluginFile.name.endsWith(".$PLUGIN_ARCHIVE_EXTENSION", ignoreCase = true))
                  ".$PLUGIN_ARCHIVE_EXTENSION"
              else ".apk"
          val finalFileName = "${PluginBuildFiles.fileStem(pluginId, pluginFile)}$fileExtension"

          if (!pluginsDir.exists()) {
            pluginsDir.mkdirs()
          }

          val finalFile = File(pluginsDir, finalFileName)

          manager.whileNotLoading {
            try {
              manager.uninstallPlugin(pluginId)
              Log.d(TAG, "Uninstalled existing version of plugin: $pluginId")
            } catch (e: Exception) {
              Log.w(TAG, "Error uninstalling existing plugin: ${e.message}")
            }
            if (manager.getPlugin(pluginId) != null) throw PluginStillLoadedException(pluginId)

            try {
              pluginFile.copyTo(finalFile, overwrite = true)
              Log.d(TAG, "Plugin file copied to: ${finalFile.absolutePath}")
              pluginFile.delete()
            } catch (e: Exception) {
              Log.e(TAG, "Failed to copy plugin file to plugins directory", e)
              throw e
            }
          }

          manager.loadPlugins()

          if (manager.getPlugin(pluginId) == null) {
            finalFile.delete()
            throw IllegalStateException(
                manager.getLoadError(pluginId)
                    ?: "Plugin \"$pluginId\" was installed but failed to load.")
          }
        }.onFailure { exception ->
          Log.e(TAG, "Failed to install plugin from file: ${pluginFile.absolutePath}", exception)
        }
      }

  override suspend fun reloadPlugins(): Result<Unit> =
      withContext(Dispatchers.IO) {
        runCatching {
          val manager = pluginManager ?: throw IllegalStateException("Plugin system not available")
          manager.loadPlugins()
        }.onFailure { exception -> Log.e(TAG, "Failed to reload plugins", exception) }
      }

  override fun isPluginManagerAvailable(): Boolean = pluginManager != null
}
