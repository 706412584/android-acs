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

import com.tom.rv2ide.templates.cgt.catalog.TemplateCatalogEntry
import com.tom.rv2ide.templates.cgt.catalog.TemplateDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TemplateItemDisplayTest {
  @Test
  fun effectiveDisplayNameFallsBackThroughManifestTemplateAndFileName() {
    assertEquals(
      "Manifest",
      effectiveDisplayNameOf("Manifest", listOf("Template"), "File.cgt"),
    )
    assertEquals(
      "Template",
      effectiveDisplayNameOf(null, listOf("", "Template"), "File.cgt"),
    )
    assertEquals(
      "File",
      effectiveDisplayNameOf("  ", emptyList(), "File.cgt"),
    )
  }

  @Test
  fun archiveDisplayNameAndVersionLabel() {
    assertEquals("Demo", archiveDisplayName("Demo.cgt"))
    assertEquals("Demo", archiveDisplayName("Demo.CGT"))
    assertEquals("Demo", archiveDisplayName("Demo"))
    assertEquals("", versionLabel(null))
    assertEquals("", versionLabel(" "))
    assertEquals("v1.0.0", versionLabel("1.0.0"))
    assertEquals("v1.2.3...", versionLabel("1.2.3.4"))
  }

  @Test
  fun itemMatchesCatalogEntryByFileNameOrDisplayName() {
    val entry =
      TemplateCatalogEntry(
        id = "hello-template",
        name = "Hello Template",
        description = "",
        version = "1.0.0",
        fileName = "HelloTemplate.cgt",
        sha256 = "a".repeat(64),
        size = 1,
      )
    val item =
      CgtFileItem(
        file = File("HelloTemplate.cgt"),
        name = "HelloTemplate.cgt",
        templates = emptyList(),
        installed = true,
        provenance = TemplateProvenance.USER,
        manifestDisplayName = "Hello Template",
      )

    assertTrue(item.matchesCatalogEntry(entry))
    assertEquals("HelloTemplate", item.displayName)

    val renamed =
      CgtFileItem(
        file = File("Renamed.cgt"),
        name = "Renamed.cgt",
        templates = emptyList(),
        installed = true,
        provenance = TemplateProvenance.USER,
        manifestDisplayName = "Hello Template",
      )
    assertTrue(renamed.matchesCatalogEntry(entry))
    assertFalse(item.matchesCatalogEntry(entry.copy(fileName = "Other.cgt", name = "Other")))
  }

  @Test
  fun descriptorDetailTextFormatsNameVersionAndDescription() {
    val descriptor =
      TemplateDescriptor(
        path = "Demo",
        name = "Demo",
        version = "1.0.0",
        description = "Description",
      )
    assertEquals("Demo\nv1.0.0\nDescription", descriptor.detailText("Unnamed"))
    assertEquals(
      "Unnamed\nDescription",
      TemplateDescriptor("Path", " ", null, "Description").detailText("Unnamed"),
    )
  }
}
