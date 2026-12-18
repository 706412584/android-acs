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

package com.tom.rv2ide.templates.cgt.catalog

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateInstallerTest {

  @Test
  fun installsValidatesAndOverwrites() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-install")
    val templates = File(dir, "templates")
    val cgt = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"), version = "1.0")
    var reloads = 0

    val installed =
        TemplateInstaller.install(cgt, "Demo.cgt", templates, overwrite = false) { reloads++ }
            .getOrThrow()
    assertEquals("Demo.cgt", installed.name)
    assertTrue(installed.isFile)
    assertEquals(1, reloads)
    assertEquals("1.0", TemplateInstaller.installedVersion(installed))

    // Same name without overwrite fails.
    assertTrue(
        TemplateInstaller.install(cgt, "Demo", templates, overwrite = false) { reloads++ }
            .isFailure)
    assertEquals(1, reloads)

    // Overwrite replaces atomically.
    val newer = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo2.cgt"), version = "2.0")
    val replaced =
        TemplateInstaller.install(newer, "Demo", templates, overwrite = true) { reloads++ }
            .getOrThrow()
    assertEquals("Demo.cgt", replaced.name)
    assertEquals("2.0", TemplateInstaller.installedVersion(replaced))
    assertEquals(2, reloads)
  }

  @Test
  fun rejectsReservedAndInvalidNames() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-install")
    val templates = File(dir, "templates")
    val cgt = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"))

    assertTrue(TemplateInstaller.install(cgt, "core", templates) {}.isFailure)
    assertTrue(TemplateInstaller.install(cgt, "CORE.cgt", templates) {}.isFailure)
    assertTrue(TemplateInstaller.install(cgt, "..", templates) {}.isFailure)
    assertTrue(TemplateInstaller.install(cgt, "bad name", templates) {}.isFailure)
    assertFalse(File(templates, "core.cgt").exists())
  }

  @Test
  fun rejectsInvalidArchive() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-install")
    val templates = File(dir, "templates")
    val broken = TemplateCatalogTestFixtures.writeCgt(File(dir, "Broken.cgt"), includeTemplateJson = false)
    assertTrue(TemplateInstaller.install(broken, "Broken", templates) {}.isFailure)
    assertFalse(File(templates, "Broken.cgt").exists())
  }

  @Test
  fun uninstallsAndProtectsReservedName() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-install")
    val templates = File(dir, "templates")
    val cgt = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"))
    val installed = TemplateInstaller.install(cgt, "Demo", templates) {}.getOrThrow()
    var reloads = 0

    assertTrue(TemplateInstaller.uninstall(installed) { reloads++ }.isSuccess)
    assertFalse(installed.exists())
    assertEquals(1, reloads)
    assertTrue(TemplateInstaller.uninstall(installed) { reloads++ }.isFailure)

    val core = File(templates, "core.cgt").apply { writeBytes(cgt.readBytes()) }
    assertTrue(TemplateInstaller.uninstall(core) {}.isFailure)
    assertTrue(core.exists())
  }

  @Test
  fun detectsUpdatesAgainstCatalogEntries() {
    val dir = TemplateCatalogTestFixtures.tempDir("tpl-install")
    val installed =
        TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"), version = "1.0.0")
    val entry =
        TemplateCatalogEntry(
            id = "demo",
            name = "Demo",
            description = "",
            version = "1.1.0",
            fileName = "demo-1.1.0.cgt",
            sha256 = "a".repeat(64),
            size = 1,
        )
    assertTrue(TemplateInstaller.isUpdateAvailable(installed, entry))
    assertFalse(TemplateInstaller.isUpdateAvailable(installed, entry.copy(version = "1.0.0")))
    assertFalse(TemplateInstaller.isUpdateAvailable(installed, entry.copy(version = "0.9.0")))
    // Not installed yet counts as an update/install candidate.
    assertTrue(TemplateInstaller.isUpdateAvailable(File(dir, "Missing.cgt"), entry))
  }
}
