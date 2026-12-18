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
import com.tom.rv2ide.plugins.host.PluginTerminalLauncher
import com.tom.rv2ide.utils.Environment
import java.io.File
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.manager.services.IdeTerminalServiceImpl
import org.appdevforall.codeonthego.plugins.services.TerminalCommandResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 01 P1 设备端验证：插件终端服务桥（真实 TermuxService 会话、bash 执行、输出捕获、Ctrl-C 停止）。
 */
@RunWith(AndroidJUnit4::class)
class PluginTerminalBridgeDeviceTest {

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val pluginId = "deviceterm"
  private lateinit var service: IdeTerminalServiceImpl

  @Before
  fun setUp() {
    PluginTerminalLauncher.initialize(context)
    service =
        IdeTerminalServiceImpl(
            pluginId = pluginId,
            sessionLabel = "DeviceTerm",
            permissions = setOf(PluginPermission.SYSTEM_COMMANDS),
            projectRootProvider = { null },
            appFilesDir = context.filesDir,
            bashProvider = { Environment.BASH_SHELL },
            launcherProvider = { PluginTerminalLauncher.getInstance() },
        )
  }

  @Test
  fun runsCommandInVisibleTerminalAndCapturesOutput() = runBlocking {
    assertTrue("bash should be installed", Environment.BASH_SHELL?.canExecute() == true)
    val result = service.runInTerminal("echo hello-plugin-terminal", null, 15_000L)
    assertTrue("expected Completed but was $result", result is TerminalCommandResult.Completed)
    result as TerminalCommandResult.Completed
    assertEquals(0, result.exitCode)
    assertTrue("output was: ${result.output}", result.output.contains("hello-plugin-terminal"))
  }

  @Test
  fun returnsRunningThenStopsWithCtrlC() = runBlocking {
    val result = service.runInTerminal("sleep 30", null, 800L)
    assertTrue("expected Running but was $result", result is TerminalCommandResult.Running)
    val running = result as TerminalCommandResult.Running
    assertTrue(running.commandId.startsWith("plug-"))

    val snapshot = service.readCommand(running.commandId)
    assertTrue("expected Running snapshot but was $snapshot", snapshot is TerminalCommandResult.Running)

    val stopped = service.stopCommand(running.commandId, 8_000L)
    assertTrue("expected Completed after stop but was $stopped", stopped is TerminalCommandResult.Completed)

    val after = service.readCommand(running.commandId)
    assertTrue("completed command should stay readable: $after", after is TerminalCommandResult.Completed)
  }

  @Test
  fun reportsMissingPermissionAndMissingTerminalFiles() = runBlocking {
    val noPerm =
        IdeTerminalServiceImpl(
            pluginId = pluginId,
            permissions = emptySet(),
            projectRootProvider = { null },
            appFilesDir = context.filesDir,
            bashProvider = { Environment.BASH_SHELL },
            launcherProvider = { PluginTerminalLauncher.getInstance() },
        )
    try {
      noPerm.runInTerminal("echo hi", null, 1000L)
      throw AssertionError("expected SecurityException without SYSTEM_COMMANDS")
    } catch (e: SecurityException) {
      assertTrue(e.message!!.contains("SYSTEM_COMMANDS"))
    }

    val noBash =
        IdeTerminalServiceImpl(
            pluginId = pluginId,
            permissions = setOf(PluginPermission.SYSTEM_COMMANDS),
            projectRootProvider = { null },
            appFilesDir = context.filesDir,
            bashProvider = { null },
            launcherProvider = { PluginTerminalLauncher.getInstance() },
        )
    val result = noBash.runInTerminal("echo hi", null, 1000L)
    assertTrue(result is TerminalCommandResult.NotStarted)
    assertNotNull((result as TerminalCommandResult.NotStarted).reason)
  }
}
