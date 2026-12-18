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
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl

import com.tom.rv2ide.templates.impl.zip.CgtTemplateBuilder
import com.tom.rv2ide.utils.Environment
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TemplateProviderImplTest {

  @get:Rule val tmp = TemporaryFolder()

  private lateinit var templatesDir: File

  @Before
  fun setUp() {
    templatesDir = tmp.newFolder("templates")
    Environment.PROJECTS_DIR = tmp.newFolder("projects")
    Environment.TEMPLATES_DIR = templatesDir
  }

  @Test
  fun `loads cgt archives from TEMPLATES_DIR and keeps built-in templates`() {
    CgtTemplateBuilder("Provider Test")
        .addTemplateFile("hello.txt", "Hello {{ APP_NAME }}!")
        .build(templatesDir)

    val provider = TemplateProviderImpl()

    assertTrue(provider.warnings.isEmpty())
    val cgtTemplates = provider.getTemplates().filter { it.templateId.startsWith("cgt:") }
    assertEquals(1, cgtTemplates.size)
    assertEquals("Provider Test", cgtTemplates.single().templateNameStr)
    assertNotNull(provider.getTemplate(cgtTemplates.single().templateId))
    // The 9 legacy built-in templates are still registered.
    assertEquals(9, provider.getTemplates().count { !it.templateId.startsWith("cgt:") })
  }

  @Test
  fun `broken archive records a warning without breaking other templates`() {
    CgtTemplateBuilder("Good Template")
        .addTemplateFile("hello.txt", "Hello {{ APP_NAME }}!")
        .build(templatesDir)
    File(templatesDir, "broken.cgt").writeBytes(byteArrayOf(1, 2, 3, 4))

    val provider = TemplateProviderImpl()

    val cgtTemplates = provider.getTemplates().filter { it.templateId.startsWith("cgt:") }
    assertEquals(1, cgtTemplates.size)
    assertTrue(
        provider.warnings.any {
          it.resId == R.string.template_read_error_archive_load &&
              (it.args.firstOrNull() as? File)?.name == "broken.cgt"
        },
    )
  }

  @Test
  fun `reload clears warnings and re-scans the directory`() {
    File(templatesDir, "broken.cgt").writeBytes(byteArrayOf(1, 2, 3, 4))
    val provider = TemplateProviderImpl()
    assertTrue(provider.warnings.isNotEmpty())

    File(templatesDir, "broken.cgt").delete()
    CgtTemplateBuilder("Reloaded Template").addStaticFile("a.txt", "a").build(templatesDir)
    provider.reload()

    assertTrue(provider.warnings.isEmpty())
    assertTrue(provider.getTemplates().any { it.templateNameStr == "Reloaded Template" })
  }
}
