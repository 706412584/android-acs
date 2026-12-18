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

package com.tom.rv2ide.quickbuild

import org.junit.Assert.assertEquals
import org.junit.Test

class DaemonJdkResolverTest {

  @Test
  fun majorOfParsesModernAndLegacyVersions() {
    assertEquals(21, DaemonJdkResolver.majorOf("21.0.1"))
    assertEquals(25, DaemonJdkResolver.majorOf("25"))
    assertEquals(17, DaemonJdkResolver.majorOf("17.0.9+11"))
    assertEquals(8, DaemonJdkResolver.majorOf("1.8.0_392"))
    assertEquals(25, DaemonJdkResolver.majorOf("jdk-25+36"))
    assertEquals(0, DaemonJdkResolver.majorOf(""))
    assertEquals(0, DaemonJdkResolver.majorOf("not-a-version"))
  }
}
