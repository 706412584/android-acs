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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplatePackageVerifierTest {

  @Test
  fun validatesAGoodArchive() {
    val dir = TemplateCatalogTestFixtures.tempDir("cgt-verify")
    val file = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"), version = "2.1")
    val report = TemplatePackageVerifier.validateArchive(file).getOrThrow()
    assertEquals("Demo", report.collectionName)
    val template = report.templates.single()
    assertEquals("Demo", template.path)
    assertEquals("Demo Template", template.name)
    assertEquals("2.1", template.version)
    assertTrue(report.totalUncompressedBytes > 0)
  }

  @Test
  fun rejectsMissingMetadata() {
    val dir = TemplateCatalogTestFixtures.tempDir("cgt-verify")
    val noTemplatesJson =
        File(dir, "no-index.cgt").apply {
          java.util.zip.ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("Demo/template/template.json"))
            zip.write("""{"name":"x"}""".toByteArray())
            zip.closeEntry()
          }
        }
    assertTrue(TemplatePackageVerifier.validateArchive(noTemplatesJson).isFailure)

    val noTemplateJson =
        TemplateCatalogTestFixtures.writeCgt(File(dir, "no-meta.cgt"), includeTemplateJson = false)
    assertTrue(TemplatePackageVerifier.validateArchive(noTemplateJson).isFailure)

    val noName =
        TemplateCatalogTestFixtures.writeCgt(
            File(dir, "no-name.cgt"),
            templatesJson = """{"templates": []}""")
    assertTrue(TemplatePackageVerifier.validateArchive(noName).isFailure)
  }

  @Test
  fun rejectsUnsafePaths() {
    val dir = TemplateCatalogTestFixtures.tempDir("cgt-verify")
    val traversalEntry =
        TemplateCatalogTestFixtures.writeCgt(
            File(dir, "traversal-entry.cgt"),
            extraEntries = mapOf("../evil.sh" to "x".toByteArray()))
    assertTrue(TemplatePackageVerifier.validateArchive(traversalEntry).isFailure)

    val absoluteEntry =
        TemplateCatalogTestFixtures.writeCgt(
            File(dir, "absolute-entry.cgt"),
            extraEntries = mapOf("/etc/evil" to "x".toByteArray()))
    assertTrue(TemplatePackageVerifier.validateArchive(absoluteEntry).isFailure)

    val traversalTemplatePath =
        TemplateCatalogTestFixtures.writeCgt(
            File(dir, "traversal-template.cgt"),
            templatesJson = """{"templates": [{"path": "../evil"}]}""")
    assertTrue(TemplatePackageVerifier.validateArchive(traversalTemplatePath).isFailure)
  }

  @Test
  fun enforcesSizeAndEntryLimits() {
    val dir = TemplateCatalogTestFixtures.tempDir("cgt-verify")
    val file = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"))
    // Tiny per-entry limit rejects the README entry.
    assertTrue(
        TemplatePackageVerifier.validateArchive(file, maxEntryBytes = 2).isFailure)
    // Tiny entry-count limit rejects the 4-entry archive.
    assertTrue(
        TemplatePackageVerifier.validateArchive(file, maxEntries = 2).isFailure)
  }

  @Test
  fun verifiesSizeAndSha256() {
    val dir = TemplateCatalogTestFixtures.tempDir("cgt-verify")
    val file = TemplateCatalogTestFixtures.writeCgt(File(dir, "Demo.cgt"))
    val sha = TemplatePackageVerifier.sha256Hex(file)
    val size = file.length()

    assertTrue(TemplatePackageVerifier.verifyArchive(file, sha, size).isSuccess)
    assertTrue(TemplatePackageVerifier.verifyArchive(file, sha.uppercase(), size).isSuccess)
    assertTrue(TemplatePackageVerifier.verifyArchive(file, "0".repeat(64), size).isFailure)
    assertTrue(TemplatePackageVerifier.verifyArchive(file, sha, size + 1).isFailure)
    assertTrue(TemplatePackageVerifier.verifyArchive(file, null, size).isFailure)
    assertTrue(TemplatePackageVerifier.verifyArchive(file, sha, null).isFailure)
    assertTrue(
        TemplatePackageVerifier.verifyArchive(File(dir, "missing.cgt"), sha, size).isFailure)
  }

  @Test
  fun sanitizesBaseNames() {
    assertEquals("Demo", TemplatePackageVerifier.sanitizeBaseName("Demo"))
    assertEquals("Demo", TemplatePackageVerifier.sanitizeBaseName("Demo.cgt"))
    assertEquals("Demo", TemplatePackageVerifier.sanitizeBaseName("a/b/Demo.CGT"))
    assertEquals("Demo", TemplatePackageVerifier.sanitizeBaseName("a\\b\\Demo.cgt"))
    assertEquals("x", TemplatePackageVerifier.sanitizeBaseName("../x"))
    assertNull(TemplatePackageVerifier.sanitizeBaseName(""))
    assertNull(TemplatePackageVerifier.sanitizeBaseName(".."))
    assertNull(TemplatePackageVerifier.sanitizeBaseName("."))
    assertNull(TemplatePackageVerifier.sanitizeBaseName("..cgt"))
    assertNull(TemplatePackageVerifier.sanitizeBaseName("has space"))
    assertNull(TemplatePackageVerifier.sanitizeBaseName("bad\nname"))
  }

  @Test
  fun compatibilityGatesOnFormatAndVersionCode() {
    val entry = TemplateCatalogTestFixtures.entryJson(minAcsVersionCode = 10).let {
      TemplateCatalog.parse("""{"schema":1,"updatedAt":"x","templates":[$it]}""").templates.single()
    }
    assertTrue(TemplatePackageVerifier.isCompatible(entry, 10))
    assertTrue(TemplatePackageVerifier.isCompatible(entry, 11))
    assertFalse(TemplatePackageVerifier.isCompatible(entry, 9))
    assertFalse(
        TemplatePackageVerifier.isCompatible(
            entry.copy(minFormat = TemplateCatalog.CURRENT_FORMAT + 1), 99))
  }
}
