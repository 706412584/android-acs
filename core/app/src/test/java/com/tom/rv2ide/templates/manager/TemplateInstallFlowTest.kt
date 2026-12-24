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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TemplateInstallFlowTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun sampleArchive(
    dir: File,
    name: String = "Demo",
  ): File =
    CgtTemplateBuilder(name)
      .description("sample")
      .addTemplateFile("README.md", "# \${{ APP_NAME }}\n")
      .addStaticFile("settings.gradle", "rootProject.name = 'Demo'\n")
      .build(dir)

  @Test
  fun prepareInstallReportsCollisionAndSuggestion() =
    runBlocking {
      val templates = tmp.newFolder("templates")
      val staging = tmp.newFolder("staging")
      val repo = TemplateCollectionRepositoryImpl(templates)
      val installed = sampleArchive(staging, "Demo")
      assertTrue(repo.installCollection(installed, "Demo", overwrite = false).isSuccess)

      val candidate = sampleArchive(staging, "Demo")
      val prepared = repo.prepareInstall(candidate, "demo.cgt").getOrThrow()

      assertEquals("demo", prepared.baseName)
      assertEquals("Demo", prepared.collision)
      assertEquals("demo-2", prepared.suggestedBaseName)
      assertEquals(listOf("Demo"), prepared.info.templateNames)
      assertTrue(candidate.exists())
    }

  @Test
  fun prepareInstallWithoutCollision() =
    runBlocking {
      val templates = tmp.newFolder("templates")
      val staging = tmp.newFolder("staging")
      val repo = TemplateCollectionRepositoryImpl(templates)
      val candidate = sampleArchive(staging, "Fresh")

      val prepared = repo.prepareInstall(candidate, "Fresh.cgt").getOrThrow()

      assertEquals("Fresh", prepared.baseName)
      assertNull(prepared.collision)
      assertNull(prepared.suggestedBaseName)
    }

  @Test
  fun prepareInstallRejectsInvalidNameAndCorruptArchive() =
    runBlocking {
      val templates = tmp.newFolder("templates")
      val staging = tmp.newFolder("staging")
      val repo = TemplateCollectionRepositoryImpl(templates)
      val candidate = sampleArchive(staging, "Demo")

      assertTrue(repo.prepareInstall(candidate, "has space").isFailure)
      assertTrue(candidate.exists())

      val broken = File(staging, "broken.cgt").apply { writeText("not a zip") }
      assertTrue(repo.prepareInstall(broken, "Broken").isFailure)
    }
}
