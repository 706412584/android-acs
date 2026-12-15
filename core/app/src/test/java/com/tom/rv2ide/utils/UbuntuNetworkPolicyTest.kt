/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

import org.junit.Assert.assertEquals
import org.junit.Test

/** 网络策略的纯逻辑（SharedPreferences 依赖 Context 的部分留给设备验证）。 */
class UbuntuNetworkPolicyTest {

  @Test
  fun normalizeModeOnlyAllowsBlockOrAllow() {
    assertEquals(UbuntuNetworkPolicy.MODE_ALLOW, UbuntuNetworkPolicy.normalizeMode(null))
    assertEquals(UbuntuNetworkPolicy.MODE_ALLOW, UbuntuNetworkPolicy.normalizeMode(""))
    assertEquals(UbuntuNetworkPolicy.MODE_ALLOW, UbuntuNetworkPolicy.normalizeMode("allow"))
    assertEquals(UbuntuNetworkPolicy.MODE_BLOCK, UbuntuNetworkPolicy.normalizeMode("block"))
    assertEquals(UbuntuNetworkPolicy.MODE_ALLOW, UbuntuNetworkPolicy.normalizeMode("BLOCK"))
    assertEquals(UbuntuNetworkPolicy.MODE_ALLOW, UbuntuNetworkPolicy.normalizeMode("garbage"))
  }

  @Test
  fun contractConstantsMatchPublishedKeys() {
    assertEquals("ubuntu_network_policy", UbuntuNetworkPolicy.PREF_KEY)
    assertEquals("allow", UbuntuNetworkPolicy.MODE_ALLOW)
    assertEquals("block", UbuntuNetworkPolicy.MODE_BLOCK)
  }
}
