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

package com.tom.rv2ide.deeplink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsumedRequestsTest {
  private fun request(name: String) = DeepLinkRequest(projectName = name)

  @Test
  fun `a consumed request is recognised`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))

    assertTrue(request("alpha") in consumed)
    assertFalse(request("beta") in consumed)
  }

  @Test
  fun `consuming a second request does not un-consume the first`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))
    consumed.add(request("beta"))

    assertTrue(request("alpha") in consumed)
    assertTrue(request("beta") in consumed)
  }

  @Test
  fun `the set survives a save and restore`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))
    consumed.add(request("beta"))

    val restored = ConsumedRequests<DeepLinkRequest>()
    restored.restore(consumed.toSavedList())

    assertTrue(request("alpha") in restored)
    assertTrue(request("beta") in restored)
  }

  @Test
  fun `restoring nothing leaves an empty set, not a stale one`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))
    consumed.restore(null)

    assertFalse(request("alpha") in consumed)
  }

  @Test
  fun `a repeated request is remembered once`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))
    consumed.add(request("alpha"))

    assertEquals(listOf(request("alpha")), consumed.toSavedList())
  }

  @Test
  fun `removing a consumed request lets an equal one be acted on again`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("alpha"))
    consumed.remove(request("alpha"))

    assertFalse(request("alpha") in consumed)
  }

  @Test
  fun `a null request is ignored`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(null)

    assertTrue(consumed.toSavedList().isEmpty())
  }

  @Test
  fun `past the cap the launch entry is pinned and the second-oldest evicted`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    repeat(40) { consumed.add(request("project$it")) }

    assertEquals(32, consumed.toSavedList().size)
    assertTrue(request("project0") in consumed)
    assertFalse(request("project8") in consumed)
    assertTrue(request("project9") in consumed)
    assertTrue(request("project39") in consumed)
  }

  @Test
  fun `re-adding a request refreshes its position rather than leaving it oldest`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    repeat(32) { consumed.add(request("project$it")) }
    consumed.add(request("project1"))
    consumed.add(request("fresh"))

    assertTrue(request("project1") in consumed)
    assertFalse(request("project2") in consumed)
  }

  @Test
  fun `re-adding the launch entry does not surrender its pin`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("project0"))
    consumed.add(request("other"))
    consumed.add(request("project0"))
    repeat(40) { consumed.add(request("flood$it")) }

    assertEquals(32, consumed.toSavedList().size)
    assertTrue(request("project0") in consumed)
  }

  @Test
  fun `an interleaved remove and re-add still leaves the launch entry pinned`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("project0"))
    consumed.add(request("other"))
    consumed.remove(request("project0"))
    consumed.add(request("project0"))
    repeat(40) { consumed.add(request("flood$it")) }

    assertTrue(request("project0") in consumed)
  }

  @Test
  fun `the pin survives a save and restore`() {
    val consumed = ConsumedRequests<DeepLinkRequest>()
    consumed.add(request("project0"))
    consumed.add(request("other"))
    consumed.add(request("project0"))

    val restored = ConsumedRequests<DeepLinkRequest>()
    restored.restore(consumed.toSavedList())
    repeat(40) { restored.add(request("flood$it")) }

    assertTrue(request("project0") in restored)
  }

  @Test
  fun `restore re-applies the cap`() {
    val oversized = (0 until 40).map { request("project$it") }

    val restored = ConsumedRequests<DeepLinkRequest>()
    restored.restore(oversized)

    assertEquals(32, restored.toSavedList().size)
    assertTrue(request("project0") in restored)
  }
}
