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

package com.tom.rv2ide.templates.impl.zip

import java.io.File
import java.util.TimeZone
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CgtTemplateBuilderTest {

  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun `every entry has the fixed reproducible time`() {
    val cgt = template().build(tmp.newFolder())

    ZipFile(cgt).use { zip ->
      val entries = zip.entries().toList()
      assertTrue(entries.isNotEmpty())
      for (entry in entries) {
        assertEquals(entry.name, CgtTemplateBuilder.fixedEntryTime(), entry.time)
      }
    }
  }

  @Test
  fun `same template gives the same bytes in another time zone`() {
    val zone = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
      val tokyo = template().build(tmp.newFolder()).readBytes()
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
      val losAngeles = template().build(tmp.newFolder()).readBytes()

      assertTrue("the bytes differ between time zones", losAngeles.contentEquals(tokyo))
    } finally {
      TimeZone.setDefault(zone)
    }
  }

  @Test
  fun `building again leaves an identical file alone`() {
    val dir = tmp.newFolder()
    val cgt = template().build(dir)
    val old = 1_000_000_000_000L
    assertTrue(cgt.setLastModified(old))

    template().build(dir)

    assertEquals("the identical .cgt was written again", old, cgt.lastModified())
  }

  @Test
  fun `building a changed template replaces the file`() {
    val dir = tmp.newFolder()
    val before = template().build(dir).length()

    // One byte changes and the length doesn't, so only a byte comparison sees the change.
    val cgt = template(data = byteArrayOf(4, 5, 7)).build(dir)

    assertEquals(before, cgt.length())
    assertTrue(entry(cgt, "TestApp/data.bin").contentEquals(byteArrayOf(4, 5, 7)))
  }

  @Test
  fun `template file content is converted to pebble syntax`() {
    val cgt = template().build(tmp.newFolder())
    val readme = String(entry(cgt, "TestApp/README.md.peb"), Charsets.UTF_8)
    assertEquals("# \${{ APP_NAME }}", readme)
  }

  @Test
  fun `absolute paths and path traversal are rejected`() {
    assertThrows(IllegalArgumentException::class.java) {
      CgtTemplateBuilder("Bad").addStaticFile("/absolute/path", "x")
    }
    assertThrows(IllegalArgumentException::class.java) {
      CgtTemplateBuilder("Bad").addStaticFile("a/../b", "x")
    }
    assertThrows(IllegalArgumentException::class.java) {
      CgtTemplateBuilder("Bad").addTemplateFile("..\\escape", "x")
    }
  }

  @Test
  fun `template name without letters or digits is rejected`() {
    assertThrows(IllegalArgumentException::class.java) {
      CgtTemplateBuilder("---").build(tmp.newFolder())
    }
  }

  @Test
  fun `metadata json contains declared options and parameters`() {
    val cgt =
        CgtTemplateBuilder("Meta App")
            .description("desc")
            .version("3.1")
            .tooltipTag("setup.meta")
            .showPackageNameOption()
            .showLanguageOption()
            .showMinSdkOption()
            .addTextParameter("API URL", "API_URL", "https://example.com")
            .addCheckboxParameter("Include tests", "INCLUDE_TESTS", true)
            .build(tmp.newFolder())

    val json = String(entry(cgt, "MetaApp/template/template.json"), Charsets.UTF_8)
    assertTrue(json.contains("\"name\": \"Meta App\""))
    assertTrue(json.contains("\"version\": \"3.1\""))
    assertTrue(json.contains("\"tooltipTag\": \"setup.meta\""))
    assertTrue(json.contains("\"packageName\": {\"identifier\": \"PACKAGE_NAME\"}"))
    assertTrue(json.contains("\"language\": {\"identifier\": \"LANGUAGE\"}"))
    assertTrue(json.contains("\"minsdk\": {\"identifier\": \"MIN_SDK\"}"))
    assertTrue(json.contains("\"API_URL\""))
    assertTrue(json.contains("\"INCLUDE_TESTS\""))
    assertFalse(json.contains("defaultSaveLocation"))
  }

  private fun template(data: ByteArray = byteArrayOf(4, 5, 6)) =
      CgtTemplateBuilder("Test App")
          .description("A test template")
          .thumbnail(byteArrayOf(1, 2, 3))
          .addTextParameter("Package name", "NPM_NAME", "my-app")
          .addTemplateFile("README.md", "# {{ APP_NAME }}")
          .addStaticFile(".gitignore", "node_modules/")
          .addStaticFile("data.bin", data)

  private fun entry(
      cgt: File,
      name: String,
  ): ByteArray = ZipFile(cgt).use { zip -> zip.getInputStream(zip.getEntry(name)).readBytes() }
}
