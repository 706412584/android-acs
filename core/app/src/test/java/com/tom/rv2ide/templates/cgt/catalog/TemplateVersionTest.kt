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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateVersionTest {

  @Test
  fun comparesNumericSegments() {
    assertTrue(TemplateVersion.compare("1.10", "1.9") > 0)
    assertTrue(TemplateVersion.compare("2", "1.9.9") > 0)
    assertEquals(0, TemplateVersion.compare("1.0", "1.0.0"))
    assertTrue(TemplateVersion.compare("1.2", "1.2.1") < 0)
    assertEquals(0, TemplateVersion.compare(null, ""))
    assertTrue(TemplateVersion.compare("1.0.0", null) > 0)
    // Non-numeric segments read as 0 rather than crashing.
    assertEquals(0, TemplateVersion.compare("1.x", "1.0"))
  }

  @Test
  fun updateAvailableOnlyWhenRemoteIsNewer() {
    assertTrue(TemplateVersion.isUpdateAvailable("1.0.0", "1.1.0"))
    assertTrue(TemplateVersion.isUpdateAvailable(null, "1.0.0"))
    assertFalse(TemplateVersion.isUpdateAvailable("1.0.0", "1.0.0"))
    assertFalse(TemplateVersion.isUpdateAvailable("2.0.0", "1.9.9"))
    assertFalse(TemplateVersion.isUpdateAvailable("1.0.0", null))
    assertFalse(TemplateVersion.isUpdateAvailable("1.0.0", ""))
  }
}
