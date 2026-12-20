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
package com.tom.rv2ide.artificial.agent.tool

import android.app.Application
import com.tom.rv2ide.ai.tool.api.ToolCategory
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** AI 插件开发工具（校验 / 构建 / 安装 / 日志）的纯逻辑与元数据测试。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginDevToolsTest {
  private val context: Application = RuntimeEnvironment.getApplication()

  private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

  private fun manifestJson(
    id: String = "sample.demo",
    version: String = "1.0.0",
    permissions: String = "[]",
    minIde: String = "1.0.0",
  ): String =
    """
    {
      "id": "$id",
      "name": "Demo Plugin",
      "version": "$version",
      "description": "demo",
      "author": "tester",
      "main_class": "com.example.demo.DemoPlugin",
      "min_ide_version": "$minIde",
      "permissions": $permissions,
      "extensions": []
    }
    """.trimIndent()

  private fun writeZip(file: File, manifest: String?) {
    file.parentFile?.mkdirs()
    ZipOutputStream(file.outputStream()).use { zip ->
      if (manifest != null) {
        zip.putNextEntry(ZipEntry("plugin.json"))
        zip.write(manifest.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
      zip.putNextEntry(ZipEntry("classes.dex"))
      zip.write(ByteArray(16))
      zip.closeEntry()
    }
  }

  @Test
  fun validatesPackageReportsHashAndUnsignedWarning() {
    val dir = tempDir("plugin-dev-valid")
    try {
      val cgp = File(dir, "demo.cgp")
      writeZip(cgp, manifestJson())
      val result = PluginDevSupport.validatePackage(context, cgp, null, emptyList())
      assertTrue(result.toString(2), result.optBoolean("valid"))
      assertEquals("sample.demo", result.getJSONObject("manifest").optString("id"))
      assertEquals(PluginDevSupport.sha256Hex(cgp), result.optString("sha256"))
      assertEquals(cgp.length(), result.optLong("sizeBytes"))
      assertTrue(result.getJSONArray("warnings").toString().contains("未签名"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun rejectsMissingManifestAndUnknownPermission() {
    val dir = tempDir("plugin-dev-invalid")
    try {
      val noManifest = File(dir, "no-manifest.cgp")
      writeZip(noManifest, null)
      val invalid = PluginDevSupport.validatePackage(context, noManifest, null, emptyList())
      assertFalse(invalid.optBoolean("valid"))
      assertTrue(invalid.getJSONArray("errors").toString().contains("plugin.json"))

      val unknownPerm = File(dir, "unknown-perm.cgp")
      writeZip(unknownPerm, manifestJson(permissions = """["not.a.permission"]"""))
      val permResult = PluginDevSupport.validatePackage(context, unknownPerm, null, emptyList())
      assertFalse(permResult.optBoolean("valid"))
      assertTrue(permResult.getJSONArray("errors").toString().contains("not.a.permission"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun findsBuiltPackagesAndWarnsOnVersionMismatch() {
    val dir = tempDir("plugin-dev-source")
    try {
      val manifest = File(dir, "src/main/resources/plugin.json")
      manifest.parentFile?.mkdirs()
      manifest.writeText(manifestJson(version = "1.0.0"))
      File(dir, "build.gradle.kts").writeText(
        "android { defaultConfig { versionName = \"1.0.1\" } }\npluginBuilder { pluginVersion = \"1.0.0\" }\n",
      )
      val source = PluginDevSupport.validateSource(context, dir)
      assertTrue(source.optBoolean("valid"))
      val warnings = source.getJSONArray("warnings").toString()
      assertTrue(warnings, warnings.contains("versionName = 1.0.1"))
      assertTrue(warnings, warnings.contains("1.0.0"))

      val cgp = File(dir, "build/plugin/demo.cgp")
      writeZip(cgp, manifestJson(version = "1.0.1"))
      assertEquals(listOf(cgp.absolutePath), PluginDevSupport.findBuiltPackages(dir).map { it.absolutePath })

      val pkg = PluginDevSupport.validatePackage(context, cgp, PluginDevSupport.readSourceManifest(dir), emptyList())
      assertTrue(pkg.optBoolean("valid"))
      val pkgWarnings = pkg.getJSONArray("warnings").toString()
      assertTrue(pkgWarnings, pkgWarnings.contains("源码 plugin.json 的 version"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun toolMetadataMatchesPermissionModel() {
    val validate = PluginValidateTool(context)
    val build = PluginBuildTool(GradleBuildTool.BuildServiceProvider { null })
    val install = PluginInstallTool(context)
    val logs = PluginLogsTool(context)

    assertEquals("plugin_validate", validate.getName())
    assertEquals(ToolCategory.READ, validate.getCategory())
    assertFalse(validate.needsConfirmation())
    assertTrue(validate.isAllowedInReadonlyMode())

    assertEquals("plugin_build", build.getName())
    assertTrue(build.needsConfirmation())
    assertTrue(build.getParameters().getJSONObject("properties").has("variant"))

    assertEquals("plugin_install", install.getName())
    assertTrue(install.needsConfirmation())
    assertTrue(install.isSensitiveCall(JSONObject().put("action", "install")))
    assertTrue(install.isSensitiveCall(JSONObject().put("action", "uninstall")))
    assertFalse(install.isSensitiveCall(JSONObject().put("action", "status")))
    assertFalse(install.isSensitiveCall(JSONObject().put("action", "enable")))

    assertEquals("plugin_logs", logs.getName())
    assertFalse(logs.needsConfirmation())
    assertTrue(logs.isAllowedInReadonlyMode())
  }
}
