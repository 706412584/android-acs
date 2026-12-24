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

package com.tom.rv2ide.idetooltips

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tooltip 长按帮助计时（04 Phase 3）。 */
class ViewUtilsTest {
  @Test
  fun longPressHelpDoublesPlatformTimeoutAndFloorsAt800ms() {
    assertEquals(800L, longPressHelpTimeoutMillis(400L))
    assertEquals(800L, longPressHelpTimeoutMillis(100L))
    assertEquals(1200L, longPressHelpTimeoutMillis(600L))
  }
}
