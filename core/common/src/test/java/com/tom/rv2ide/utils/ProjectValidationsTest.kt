/*
 *  This file is part of AndroidIDE.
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
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

import java.io.File
import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectValidationsTest {
  @JvmField @Rule val tempFolder = TemporaryFolder()

  private fun makeValidProject(parent: File, name: String): File {
    val project = File(parent, name).apply { mkdirs() }
    val appDir = File(project, "app").apply { mkdirs() }
    File(project, "build.gradle.kts").writeText("// stub")
    File(project, "gradle/wrapper").mkdirs()
    File(project, "gradle/wrapper/gradle-wrapper.properties").writeText("// stub")
    File(appDir, "build.gradle.kts").writeText("// stub")
    return project
  }

  @Test
  fun `resolves an existing project by name`() {
    val root = tempFolder.newFolder("projects")
    val project = makeValidProject(root, "MyApp")

    val lookup = lookupValidProjectByName(root, "MyApp")
    assertTrue(lookup is ProjectNameLookup.Found)
    assertEquals(project.canonicalFile, (lookup as ProjectNameLookup.Found).dir.canonicalFile)
  }

  @Test
  fun `unknown project name yields NotFound`() {
    val root = tempFolder.newFolder("projects")
    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, "DoesNotExist"))
  }

  @Test
  fun `NFC-normalized name matches an NFD on-disk project directory`() {
    val root = tempFolder.newFolder("projects")
    val nfc = Normalizer.normalize("Café", Normalizer.Form.NFC)
    val nfd = Normalizer.normalize("Café", Normalizer.Form.NFD)
    assertTrue(nfd != nfc)
    val project = makeValidProject(root, nfd)

    val lookup = lookupValidProjectByName(root, nfc)
    assertTrue(lookup is ProjectNameLookup.Found)
    assertEquals(project.canonicalFile, (lookup as ProjectNameLookup.Found).dir.canonicalFile)
  }

  @Test
  fun `dot-dot traversal outside projectsRoot is rejected`() {
    val base = tempFolder.newFolder("base")
    val root = File(base, "projects").apply { mkdirs() }
    makeValidProject(base, "outside")

    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, "../outside"))
  }

  @Test
  fun `a single-segment 'dot-dot' name is rejected`() {
    val base = makeValidProject(tempFolder.root, "base")
    val root = File(base, "projects").apply { mkdirs() }

    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, ".."))
  }

  @Test
  fun `lookup reports NotFound for traversal attempts and empty names`() {
    val root = tempFolder.newFolder("projects")

    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, "../etc"))
    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, "."))
    assertEquals(ProjectNameLookup.NotFound, lookupValidProjectByName(root, ""))
  }

  @Test
  fun `projectNamesMatch tolerates NFC and NFD spellings`() {
    val nfc = Normalizer.normalize("Café", Normalizer.Form.NFC)
    val nfd = Normalizer.normalize("Café", Normalizer.Form.NFD)
    assertTrue(projectNamesMatch(nfc, nfd))
    assertTrue(projectNamesMatch("MyApp", "MyApp"))
    assertFalse(projectNamesMatch("MyApp", "Other"))
  }

  @Test
  fun `the no-IO shortcut answers the same-parent case and defers the rest`() {
    val root = tempFolder.newFolder("projects")

    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, "MyApp").path, "MyApp", root) == true)

    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, "MyApp").path, "Other", root) == false)
    assertTrue(deepLinkTargetOfOpenProjectWithoutIo("", "MyApp", root) == false)

    val elsewhere = tempFolder.newFolder("elsewhere")
    assertNull(deepLinkTargetOfOpenProjectWithoutIo(File(elsewhere, "MyApp").path, "MyApp", root))
  }

  @Test
  fun `the no-IO shortcut normalizes accented names on both sides`() {
    val root = tempFolder.newFolder("projects2")
    val nfd = "Cafe\u0301"
    val nfc = Normalizer.normalize(nfd, Normalizer.Form.NFC)

    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, nfd).path, nfc, root) == true)
    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, nfc).path, nfd, root) == true)
  }

  @Test
  fun `the nullable variant reports null, not false, when a path cannot be canonicalised`() {
    val root = tempFolder.newFolder("projects3")
    val unresolvable = "/nonexistent\u0000dir/MyApp"
    val nullable =
        try {
          deepLinkTargetOfOpenProjectOrNull(unresolvable, "MyApp", root)
        } catch (e: Exception) {
          Assume.assumeNoException("Platform rejects NUL in File paths", e)
          return
        }
    assertNull(nullable)
    val bool =
        try {
          isDeepLinkTargetOfOpenProject(unresolvable, "MyApp", root)
        } catch (e: Exception) {
          Assume.assumeNoException("Platform rejects NUL in File paths", e)
          return
        }
    assertFalse(bool)
  }

  @Test
  fun `the wildcard targets the open project wherever it lives`() {
    val root = tempFolder.newFolder("projects4")
    val elsewhere = tempFolder.newFolder("elsewhere")
    val wildcard = DEEP_LINK_WILDCARD_PROJECT

    assertTrue(isDeepLinkTargetOfOpenProject(File(root, "MyApp").path, wildcard, root))
    assertTrue(isDeepLinkTargetOfOpenProject(File(elsewhere, "Other").path, wildcard, root))
  }

  @Test
  fun `the wildcard targets nothing when no project is open`() {
    val root = tempFolder.newFolder("projects5")
    assertFalse(isDeepLinkTargetOfOpenProject("", DEEP_LINK_WILDCARD_PROJECT, root))
    assertFalse(isDeepLinkTargetOfOpenProject("  ", DEEP_LINK_WILDCARD_PROJECT, root))
  }

  @Test
  fun `the disk-free check does not treat the wildcard as a project name`() {
    val root = tempFolder.newFolder("projects6")
    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, "<*>").path, "<*>", root) == true)
    assertTrue(deepLinkTargetOfOpenProjectWithoutIo(File(root, "MyApp").path, "<*>", root) == false)
  }

  @Test
  fun `isValidProjectDirectory accepts ACS project shapes`() {
    val root = tempFolder.newFolder("shapes")

    val gradle = makeValidProject(root, "GradleApp")
    assertTrue(isValidProjectDirectory(gradle))

    val esp32 = File(root, "Esp32").apply { mkdirs() }
    File(esp32, "platformio.ini").writeText("[env]")
    assertTrue(isValidProjectDirectory(esp32))

    val stm32 = File(root, "Stm32").apply { mkdirs() }
    File(stm32, "ld").mkdirs()
    File(stm32, "ld/link.ld").writeText("/* ld */")
    assertTrue(isValidProjectDirectory(stm32))

    val flutter = File(root, "FlutterApp").apply { mkdirs() }
    File(flutter, "android").mkdirs()
    File(flutter, "android/build.gradle.kts").writeText("// shell")
    assertTrue(isValidProjectDirectory(flutter))

    val plugin = File(root, "Plugin").apply { mkdirs() }
    File(plugin, "libs").mkdirs()
    File(plugin, "libs/plugin-api.jar").writeText("jar")
    File(plugin, "build.gradle.kts").writeText("// plugin")
    assertTrue(isValidProjectDirectory(plugin))

    val empty = File(root, "Empty").apply { mkdirs() }
    assertFalse(isValidProjectDirectory(empty))
  }
}
