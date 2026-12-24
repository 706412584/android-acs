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

package com.tom.rv2ide.plugins

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom.rv2ide.actions.ActionItem
import com.tom.rv2ide.actions.ActionsRegistry
import com.tom.rv2ide.utils.EditorActivityActions
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.BuildActionExtension
import org.appdevforall.codeonthego.plugins.extensions.CommandSpec
import org.appdevforall.codeonthego.plugins.extensions.PluginBuildAction
import org.appdevforall.codeonthego.plugins.extensions.ToolbarActionIds
import org.appdevforall.codeonthego.plugins.manager.build.PluginBuildActionManager
import org.appdevforall.codeonthego.plugins.manager.loaders.ManifestBuildAction
import org.appdevforall.codeonthego.plugins.manager.loaders.PluginManifest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 01 P1 设备端验证：插件构建动作（manifest `build_actions` 与 `BuildActionExtension`）经
 * `PluginBuildActionManager` 注册进编辑器工具栏（`EditorActivityActions.refreshPluginBuildActions`），
 * 卸载清理后动作消失，`toolbarActionsToHide` 只放行 `BUILD_HIDEABLE` 白名单。
 */
@RunWith(AndroidJUnit4::class)
class PluginBuildActionDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val pluginId = "devbuildaction"
  private val actionId = "hello"
  private val manifestItemId = "plugin.build.$pluginId.$actionId"
  private val extensionItemId = "plugin.build.$pluginId.run"
  private val registry = ActionsRegistry.getInstance()

  @Before
  fun setUp() {
    cleanup()
  }

  @After
  fun tearDown() {
    cleanup()
  }

  private fun cleanup() {
    val manager = PluginBuildActionManager.getInstance()
    manager.cleanupPlugin(pluginId)
    registry.unregisterAction(manifestItemId)
    registry.unregisterAction(extensionItemId)
    EditorActivityActions.refreshPluginBuildActions(context)
  }

  private fun manifest() =
    PluginManifest(
      id = pluginId,
      name = "Dev Build Action",
      version = "1.0.0",
      description = "",
      author = "test",
      mainClass = "com.example.DevPlugin",
      minIdeVersion = "1.0.0",
      buildActions =
        listOf(
          ManifestBuildAction(
            id = actionId,
            name = "Hello Build",
            command = "echo",
            arguments = listOf("hi"),
          ),
        ),
    )

  @Test
  fun manifestBuildActionAppearsOnToolbarAndDisappearsAfterCleanup() {
    assertNull(registry.findAction(ActionItem.Location.EDITOR_TOOLBAR, manifestItemId))

    val manager = PluginBuildActionManager.getInstance()
    manager.registerManifestActions(pluginId, "Dev Build Action", manifest())
    EditorActivityActions.refreshPluginBuildActions(context)

    val action = registry.findAction(ActionItem.Location.EDITOR_TOOLBAR, manifestItemId)
    assertNotNull(action)
    assertEquals("Hello Build", action!!.label)

    manager.cleanupPlugin(pluginId)
    EditorActivityActions.refreshPluginBuildActions(context)
    assertNull(registry.findAction(ActionItem.Location.EDITOR_TOOLBAR, manifestItemId))
  }

  @Test
  fun extensionBuildActionsAreRegisteredAndHiddenIdsRespectAllowlist() {
    val extension =
      object : BuildActionExtension {
        override fun initialize(context: PluginContext): Boolean = true

        override fun activate(): Boolean = true

        override fun deactivate(): Boolean = true

        override fun dispose() {}

        override fun getBuildActions(): List<PluginBuildAction> =
          listOf(
            PluginBuildAction(
              id = "run",
              name = "Run Extension",
              description = "",
              command = CommandSpec.ShellCommand("echo"),
            ),
          )

        override fun toolbarActionsToHide(): Set<String> = setOf(ToolbarActionIds.QUICK_RUN, ToolbarActionIds.SAVE)
      }

    val manager = PluginBuildActionManager.getInstance()
    manager.registerPlugin(pluginId, "Dev Extension", extension)

    assertEquals(
      listOf("run"),
      manager.getAllBuildActions().filter { it.pluginId == pluginId }.map { it.action.id },
    )
    val hidden = manager.getHiddenActionIds()
    assertTrue(ToolbarActionIds.QUICK_RUN in hidden)
    assertFalse(ToolbarActionIds.SAVE in hidden)

    EditorActivityActions.refreshPluginBuildActions(context)
    assertNotNull(registry.findAction(ActionItem.Location.EDITOR_TOOLBAR, extensionItemId))

    manager.cleanupPlugin(pluginId)
    EditorActivityActions.refreshPluginBuildActions(context)
    assertNull(registry.findAction(ActionItem.Location.EDITOR_TOOLBAR, extensionItemId))
    assertFalse(ToolbarActionIds.QUICK_RUN in manager.getHiddenActionIds())
  }
}
