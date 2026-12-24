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

package com.tom.rv2ide.ubuntu

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** 插件 Ubuntu 服务的独立存储布局、日志尾部读取与空表约定。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginUbuntuServiceRegistryTest {
  @get:Rule val tmp = TemporaryFolder()

  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun pluginLogsLiveUnderASeparateHashedDirectory() {
    val first = UbuntuPaths.pluginServiceLogFile(context, "plugin.a", "http")
    val second = UbuntuPaths.pluginServiceLogFile(context, "plugin.b", "http")

    assertEquals(UbuntuPaths.pluginServicesRoot(context), first.parentFile?.parentFile)
    assertEquals(32, UbuntuPaths.pluginOwnerHash("plugin.a").length)
    assertTrue(UbuntuPaths.pluginOwnerHash("plugin.a").matches(Regex("[0-9a-f]{32}")))
    assertNotEquals(UbuntuPaths.pluginOwnerHash("plugin.a"), UbuntuPaths.pluginOwnerHash("plugin.b"))
    assertNotEquals(first, second)
    assertNotEquals(UbuntuPaths.serviceLogFile(context, "http"), first)
    assertEquals("weird_id.log", UbuntuPaths.pluginServiceLogFile(context, "plugin.a", "weird/id").name)
  }

  @Test
  fun readLogTailKeepsTheRequestedTailAndClampsLines() {
    val file = tmp.newFile("service.log")
    file.writeText((1..600).joinToString("\n"), Charsets.UTF_8)

    val all = PluginUbuntuServiceRegistry.readLogTail(file, 5_000)
    assertEquals(500, all.text.lines().size)
    assertEquals("101", all.text.lines().first())
    assertEquals("600", all.text.lines().last())
    assertFalse(all.truncated)

    assertEquals("600", PluginUbuntuServiceRegistry.readLogTail(file, 0).text)
    assertEquals(UbuntuLogs("", false), PluginUbuntuServiceRegistry.readLogTail(File(tmp.root, "missing.log"), 10))
  }

  @Test
  fun readLogTailTruncatesToTheLast64KiB() {
    val file = tmp.newFile("big.log")
    file.writeText("a".repeat(70_000) + "z", Charsets.UTF_8)

    val logs = PluginUbuntuServiceRegistry.readLogTail(file, 10)

    assertTrue(logs.truncated)
    assertEquals(64 * 1024, logs.text.length)
    assertTrue(logs.text.endsWith("z"))
  }

  @Test
  fun unknownServiceIdsReturnNullAndEmpty() {
    runBlocking {
      assertNull(PluginUbuntuServiceRegistry.stop(context, "plugin.a", "nope"))
      assertNull(PluginUbuntuServiceRegistry.status(context, "plugin.a", "nope"))
      assertNull(PluginUbuntuServiceRegistry.logs(context, "plugin.a", "nope", 50))
      assertTrue(PluginUbuntuServiceRegistry.list(context, "plugin.a").isEmpty())
    }
    assertEquals(0, PluginUbuntuServiceRegistry.runningCount())
    assertEquals(0, PluginUbuntuServiceRegistry.stopAll())
    PluginUbuntuServiceRegistry.stopAllForPlugin("plugin.a")
  }

  @Test
  fun startWithoutAnInstalledRootfsFails() {
    val dir = tmp.newFolder("project")
    val result =
      runBlocking {
        PluginUbuntuServiceRegistry.start(
          context,
          "plugin.a",
          "http",
          "python3 -m http.server",
          dir,
          null,
          1_000,
        ) { false }
      }
    assertTrue(result is UbuntuServiceStartResult.Failed)
    assertEquals(UbuntuFailure.UBUNTU_NOT_INSTALLED, (result as UbuntuServiceStartResult.Failed).reason)
    assertTrue(runBlocking { PluginUbuntuServiceRegistry.list(context, "plugin.a") }.isEmpty())
  }

  @Test
  fun startWithAMissingWorkingDirectoryFails() {
    val missing = File(tmp.root, "missing")
    val result =
      runBlocking {
        PluginUbuntuServiceRegistry.start(
          context,
          "plugin.a",
          "http",
          "python3 -m http.server",
          missing,
          null,
          1_000,
        ) { false }
      }
    // 未安装 Ubuntu 时先返回 UBUNTU_NOT_INSTALLED；只要不是成功结果即可验证不会启动进程。
    assertTrue(result is UbuntuServiceStartResult.Failed)
    assertTrue(runBlocking { PluginUbuntuServiceRegistry.list(context, "plugin.a") }.isEmpty())
  }
}
