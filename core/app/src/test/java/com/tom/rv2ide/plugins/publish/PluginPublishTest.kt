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
package com.tom.rv2ide.plugins.publish

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 用户投稿（#70）纯函数与读包逻辑的单元测试。 */
class PluginPublishTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun manifest(
    id: String = "demo.plugin",
    name: String = "Demo",
    version: String = "1.0.0",
    description: String = "demo plugin",
  ) = PluginSubmissionManifest(
    id = id,
    name = name,
    version = version,
    description = description,
    author = "Tester",
    mainClass = "com.example.DemoPlugin",
  )

  private fun manifestJson(
    id: String = "demo.plugin",
    version: String = "1.0.0",
  ) = JSONObject()
    .put("id", id)
    .put("name", "Demo")
    .put("version", version)
    .put("description", "demo plugin")
    .put("author", "Tester")
    .put("main_class", "com.example.DemoPlugin")
    .toString()

  private fun zip(
    file: File,
    entries: Map<String, ByteArray>,
  ) {
    ZipOutputStream(file.outputStream()).use { out ->
      entries.forEach { (name, bytes) ->
        out.putNextEntry(ZipEntry(name))
        out.write(bytes)
        out.closeEntry()
      }
    }
  }

  @Test
  fun targetPathMapsOnlyPluginJsonAndCgp() {
    assertEquals("plugins/demo.plugin/plugin.json", PluginPublisher.targetPath("demo.plugin", "plugin.json"))
    assertEquals("plugins/demo.plugin/demo.cgp", PluginPublisher.targetPath("demo.plugin", "demo.cgp"))
    assertEquals("plugins/demo.plugin/Demo.CGP", PluginPublisher.targetPath("demo.plugin", "Demo.CGP"))
    assertNull(PluginPublisher.targetPath("demo.plugin", "../evil"))
    assertNull(PluginPublisher.targetPath("demo.plugin", "/abs/plugin.json"))
    assertNull(PluginPublisher.targetPath("demo.plugin", "META-INF/plugin.json"))
    assertNull(PluginPublisher.targetPath("../bad", "plugin.json"))
    assertNull(PluginPublisher.targetPath("demo.plugin", "sub/demo.cgp"))
    assertNull(PluginPublisher.targetPath("demo.plugin", "demo.cgp\\x"))
  }

  @Test
  fun packageFileNameSanitizesAndFallsBack() {
    assertEquals("demo.cgp", PluginPublisher.packageFileName("demo.plugin", "demo.cgp"))
    assertEquals("my-plug.cgp", PluginPublisher.packageFileName("demo.plugin", "C:\\tmp\\my-plug.CGP"))
    assertEquals("README.cgp", PluginPublisher.packageFileName("demo.plugin", "README.cgp"))
    assertEquals("demo.plugin.cgp", PluginPublisher.packageFileName("demo.plugin", "bad name!.cgp"))
    assertEquals("demo.plugin.cgp", PluginPublisher.packageFileName("demo.plugin", null))
  }

  @Test
  fun preflightRejectsInvalidMetadataAndOldVersions() {
    assertNull(PluginPublisher.preflight(manifest(), listOf("plugin.json", "demo.cgp"), null, 100))
    assertNotNull(PluginPublisher.preflight(manifest(id = "-bad"), listOf("plugin.json", "demo.cgp"), null))
    assertNotNull(PluginPublisher.preflight(manifest(version = "v1"), listOf("plugin.json", "demo.cgp"), null))
    assertNotNull(
      PluginPublisher.preflight(
        manifest(description = ""),
        listOf("plugin.json", "demo.cgp"),
        null,
      ),
    )
    assertNotNull(PluginPublisher.preflight(manifest(), listOf("plugin.json"), null))
    assertNotNull(
      PluginPublisher.preflight(
        manifest(),
        listOf("plugin.json", "demo.cgp"),
        publishedVersion = "1.0.0",
      ),
    )
    assertNull(
      PluginPublisher.preflight(
        manifest(version = "1.0.1"),
        listOf("plugin.json", "demo.cgp"),
        publishedVersion = "1.0.0",
      ),
    )
  }

  @Test
  fun readPackageReadsManifestAndCgpBytes() {
    val file = File(tmp.root, "demo.cgp")
    zip(
      file,
      mapOf(
        "plugin.json" to manifestJson().toByteArray(),
        "classes.dex" to byteArrayOf(1, 2, 3),
      ),
    )
    val pkg = PluginPublisher.readPackage(file).getOrThrow()
    assertEquals("demo.plugin", pkg.manifest.id)
    assertEquals("1.0.0", pkg.manifest.version)
    assertEquals("demo.cgp", pkg.packageName)
    assertEquals(file.length(), pkg.totalBytes)
    assertTrue(pkg.packageBytes.isNotEmpty())

    val bad = File(tmp.root, "bad.cgp")
    zip(bad, mapOf("classes.dex" to byteArrayOf(1)))
    assertTrue(PluginPublisher.readPackage(bad).isFailure)

    val unsafe = File(tmp.root, "unsafe.cgp")
    zip(unsafe, mapOf("plugin.json" to manifestJson().toByteArray(), "../evil" to byteArrayOf(1)))
    assertTrue(PluginPublisher.readPackage(unsafe).isFailure)

    val notZip = File(tmp.root, "notzip.cgp").apply { writeText("hello") }
    assertTrue(PluginPublisher.readPackage(notZip).isFailure)
  }

  @Test
  fun reviewPathsAndBranchParsing() {
    assertEquals("demo.plugin", PluginReview.pathToPluginId("plugins/demo.plugin/plugin.json"))
    assertNull(PluginReview.pathToPluginId("plugins/demo.plugin/demo.cgp"))
    assertNull(PluginReview.pathToPluginId("plugins/../plugin.json"))

    // 审核合并前只允许投稿插件的两个路径，网页 PR 夹带 tools/ 或 .github/ 改动必须被拒。
    assertTrue(PluginReview.isSubmissionPath("demo.plugin", "plugins/demo.plugin/plugin.json"))
    assertTrue(PluginReview.isSubmissionPath("demo.plugin", "plugins/demo.plugin/Demo.CGP"))
    assertFalse(PluginReview.isSubmissionPath("demo.plugin", "plugins/demo.plugin/payload/demo.cgp"))
    assertFalse(PluginReview.isSubmissionPath("demo.plugin", "tools/validate.py"))
    assertFalse(PluginReview.isSubmissionPath("demo.plugin", ".github/workflows/build-index.yml"))
    assertFalse(PluginReview.isSubmissionPath("demo.plugin", "plugins/demo.plugin/../x.cgp"))
    assertFalse(PluginReview.isSubmissionPath("demo.plugin", "plugins/other/plugin.json"))

    assertEquals("demo.plugin", PluginReview.pluginIdOf("submission/demo.plugin-1.0.0"))
    assertEquals("my-plugin", PluginReview.pluginIdOf("submission/my-plugin-1.2.3-beta"))
    assertNull(PluginReview.pluginIdOf("other/demo.plugin-1.0.0"))

    val pull =
      GitHubApi.ReviewPull(
        number = 7,
        title = "t",
        branch = "submission/demo.plugin-1.0.0",
        author = "someone",
        htmlUrl = "https://example/pr/7",
        headSha = "abc",
      )
    assertEquals("abc", PluginReview.manifestRef(pull))
    assertFalse(PluginPublisher.branchName("demo.plugin", "1.0.0+meta").contains("+"))
    assertTrue(PluginPublisher.prBody(manifest()).contains("demo.plugin"))
  }

  @Test
  fun githubApiParsesPullsAndDeletedEntries() {
    val body =
      """
      [
        {"number":3,"title":"插件投稿：Demo 1.0.0","html_url":"https://x/pull/3",
         "head":{"ref":"submission/demo.plugin-1.0.0","sha":"abc"},
         "user":{"login":"alice"},"state":"open","updated_at":"2026-12-21T00:00:00Z"},
        {"number":2,"title":"old","html_url":"https://x/pull/2",
         "head":{"ref":"b","sha":"def"},"user":{"login":"bob"},
         "state":"closed","merged_at":"2026-12-20T00:00:00Z","updated_at":"2026-12-20T00:00:00Z"}
      ]
      """.trimIndent()
    val pulls = GitHubApi.parsePulls(body)
    assertEquals(2, pulls.size)
    assertNull(pulls[0].mergedAt)
    assertEquals("2026-12-20T00:00:00Z", pulls[1].mergedAt)

    val dirApi = """[{"name":"plugin.json","type":"file"},{"name":"sub","type":"dir"}]"""
    assertEquals(listOf("plugin.json"), GitHubApi.parseDirFileNames(dirApi))

    val deletion = GitHubApi.deletionEntry("plugins/demo.plugin/old.cgp")
    assertEquals("plugins/demo.plugin/old.cgp", deletion.getString("path"))
    assertTrue(deletion.isNull("sha"))
  }
}
