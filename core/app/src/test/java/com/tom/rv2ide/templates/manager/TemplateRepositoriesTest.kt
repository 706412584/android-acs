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

import com.tom.rv2ide.templates.impl.zip.CgtTemplateBuilder
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TemplateRepositoriesTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun sampleArchive(dir: File, name: String = "Demo"): File =
      CgtTemplateBuilder(name)
          .description("sample")
          .addTemplateFile("README.md", "# \${{ APP_NAME }}\n")
          .addStaticFile("settings.gradle", "rootProject.name = 'Demo'\n")
          .build(dir)

  @Test
  fun listInstallUninstallTemplateFiles() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    val archive = sampleArchive(downloads, "Demo")
    val repo = TemplateRepositoryImpl(templates, downloads)

    val listed = repo.listTemplateFiles().getOrThrow()
    assertEquals(1, listed.size)
    val item = listed.single()
    assertFalse(item.installed)
    assertEquals(TemplateProvenance.USER, item.provenance)
    assertTrue(item.templates.isNotEmpty())

    assertTrue(repo.installTemplate(item).isSuccess)
    val afterInstall = repo.listTemplateFiles().getOrThrow()
    assertEquals(1, afterInstall.size)
    assertTrue(afterInstall.single().installed)
    assertTrue(File(templates, archive.name).isFile)

    assertTrue(repo.uninstallTemplate(afterInstall.single()).isSuccess)
    assertFalse(File(templates, archive.name).exists())
    // 下载目录原文件仍在，列表重新出现未安装项。
    assertEquals(false, repo.listTemplateFiles().getOrThrow().single().installed)
  }

  @Test
  fun pluginPrefixMarksProvenanceAndCoreArchiveIsHidden() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    val built = sampleArchive(downloads, "plugin_demo_1")
    assertTrue(built.renameTo(File(downloads, "plugin_demo_1.cgt")))
    sampleArchive(downloads, "core")
    val repo = TemplateRepositoryImpl(templates, downloads)

    val listed = repo.listTemplateFiles().getOrThrow()
    assertEquals(1, listed.size)
    assertEquals(TemplateProvenance.PLUGIN, listed.single().provenance)
  }

  @Test
  fun collectionRepositoryInspectsInstallsAndDetectsCollision() = runBlocking {
    val templates = tmp.newFolder("templates")
    val staging = tmp.newFolder("staging")
    val candidate = sampleArchive(staging, "MyCollection")
    val repo = TemplateCollectionRepositoryImpl(templates)

    val info = repo.inspectCollection(candidate).getOrThrow()
    assertEquals(listOf("MyCollection"), info.templateNames)

    assertTrue(repo.installCollection(candidate, "MyCollection", overwrite = false).isSuccess)
    assertFalse("successful install removes the staged candidate", candidate.exists())
    assertTrue(File(templates, "MyCollection.cgt").isFile)
    assertEquals("MyCollection", repo.findExistingCollision("mycollection"))

    val second = sampleArchive(staging, "MyCollection")
    assertTrue(repo.installCollection(second, "mycollection", overwrite = false).isFailure)
    assertTrue("failed install leaves candidate for retry", second.exists())
    assertTrue(repo.installCollection(second, "mycollection", overwrite = true).isSuccess)
    // 覆盖安装保留已有大小写，不产生大小写不同的重复文件（按目录项名断言，兼容大小写不敏感文件系统）。
    assertEquals(listOf("MyCollection.cgt"), templates.listFiles()!!.map { it.name })
    assertTrue(File(templates, "MyCollection.cgt").isFile)
  }

  @Test
  fun collectionRepositoryRejectsReservedAndTraversalNames() = runBlocking {
    val templates = tmp.newFolder("templates")
    val staging = tmp.newFolder("staging")
    val candidate = sampleArchive(staging, "X")
    val repo = TemplateCollectionRepositoryImpl(templates)

    assertTrue(repo.installCollection(candidate, "core", overwrite = false).isFailure)
    assertTrue(repo.installCollection(candidate, "../escape", overwrite = false).isFailure)
    assertTrue(candidate.exists())
  }

  @Test
  fun downloadRepositoryFiltersPlaceholdersCoreAndSortsNewestFirst() = runBlocking {
    val downloads = tmp.newFolder("downloads")
    val older = File(downloads, "older.cgt").apply { writeText("a") }
    val newer = File(downloads, "newer.cgt").apply { writeText("b") }
    older.setLastModified(1_000L)
    newer.setLastModified(2_000L)
    File(downloads, ".pending-123-new.cgt").writeText("x")
    File(downloads, ".trashed-456-old.cgt").writeText("x")
    File(downloads, "core.cgt").writeText("x")

    val listed = DownloadFilesRepositoryImpl(downloads).list("cgt")

    assertEquals(listOf("newer.cgt", "older.cgt"), listed.map { it.file.name })
    assertNotNull(listed.first().size)
    assertNull(
        listed.firstOrNull { it.file.name.equals("core.cgt", ignoreCase = true) })
  }

  @Test
  fun corruptArchiveIsSkippedWithoutHidingOtherTemplates() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    sampleArchive(downloads, "Good")
    File(downloads, "broken.cgt").writeText("not a zip")
    val repo = TemplateRepositoryImpl(templates, downloads)

    val listed = repo.listTemplateFiles().getOrThrow()

    assertEquals(listOf("Good.cgt"), listed.map { it.name })
  }

  @Test
  fun installedArchiveTakesPrecedenceOverSameNamedDownload() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    val installedCopy = sampleArchive(templates, "Demo")
    val downloadedCopy = sampleArchive(downloads, "Demo")
    assertEquals("Demo.cgt", installedCopy.name)
    assertEquals("Demo.cgt", downloadedCopy.name)
    val repo = TemplateRepositoryImpl(templates, downloads)

    val listed = repo.listTemplateFiles().getOrThrow()

    assertEquals(1, listed.size)
    assertTrue(listed.single().installed)
    assertEquals(templates.canonicalPath, listed.single().file.parentFile!!.canonicalPath)
  }

  @Test
  fun collectionRepositoryRejectsCorruptArchive() = runBlocking {
    val templates = tmp.newFolder("templates")
    val bad = File(tmp.root, "bad.cgt").apply { writeText("not a zip") }
    val repo = TemplateCollectionRepositoryImpl(templates)

    assertTrue(repo.inspectCollection(bad).isFailure)
    assertTrue(repo.installCollection(bad, "Bad", overwrite = false).isFailure)
    assertFalse(File(templates, "Bad.cgt").exists())
  }

  @Test
  fun collectionInstallNotifiesReloadAndEmitsInstall() = runBlocking {
    val templates = tmp.newFolder("templates")
    val staging = tmp.newFolder("staging")
    var reloads = 0
    val repo = TemplateCollectionRepositoryImpl(templates) { reloads++ }
    val candidate = sampleArchive(staging, "Signal")
    val emitted = CompletableDeferred<Unit>()
    val collector =
        launch(start = CoroutineStart.UNDISPATCHED) {
          repo.installs.first()
          emitted.complete(Unit)
        }

    assertTrue(repo.installCollection(candidate, "Signal", overwrite = false).isSuccess)

    emitted.await()
    collector.cancel()
    assertEquals(1, reloads)
  }

  @Test
  fun installTemplateRejectsExistingTargetAndKeepsSource() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    sampleArchive(templates, "Demo")
    val source = sampleArchive(tmp.newFolder("staging"), "Demo")
    val repo = TemplateRepositoryImpl(templates, downloads)
    val item =
        CgtFileItem(
            file = source,
            name = source.name,
            templates = emptyList(),
            installed = false,
            provenance = TemplateProvenance.USER,
        )

    val result = repo.installTemplate(item)

    assertTrue(result.isFailure)
    assertTrue("failed install leaves the source file in place", source.exists())
    assertEquals(1, templates.listFiles()!!.size)
  }

  @Test
  fun deleteDownloadFileOnlyRemovesUninstalledItems() = runBlocking {
    val templates = tmp.newFolder("templates")
    val downloads = tmp.newFolder("downloads")
    val source = sampleArchive(downloads, "Demo")
    val repo = TemplateRepositoryImpl(templates, downloads)
    val item = repo.listTemplateFiles().getOrThrow().single()

    assertTrue(repo.deleteDownloadFile(item).isSuccess)
    assertFalse(source.exists())
    assertTrue(repo.listTemplateFiles().getOrThrow().isEmpty())

    val installedSource = sampleArchive(downloads, "Again")
    assertTrue(repo.installTemplate(repo.listTemplateFiles().getOrThrow().single()).isSuccess)
    val installed = repo.listTemplateFiles().getOrThrow().single { it.installed }
    assertTrue(repo.deleteDownloadFile(installed).isFailure)
    assertTrue(installedSource.exists())
  }
}
