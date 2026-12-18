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

package com.tom.rv2ide.artificial.agent

import org.appdevforall.codeonthego.plugins.net.NetworkLocality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderUrlValidatorTest {

  @Test
  fun acceptsHttpsForAnyHost() {
    val public = ProviderUrlValidator.validate("https://api.deepseek.com/v1")
    assertTrue(public.ok)
    assertEquals(ProviderUrlValidator.Outcome.OK, public.outcome)
    assertNotNull(public.url)
    assertEquals(NetworkLocality.PUBLIC, public.url!!.locality)

    assertTrue(ProviderUrlValidator.validate("https://127.0.0.1:8443").ok)
  }

  @Test
  fun allowsCleartextLoopbackAndPrivateNetwork() {
    val loopback = ProviderUrlValidator.validate("http://127.0.0.1:11434/v1")
    assertTrue(loopback.ok)
    assertEquals(NetworkLocality.LOOPBACK, loopback.url!!.locality)

    val localhost = ProviderUrlValidator.validate("http://localhost:8080/v1")
    assertTrue(localhost.ok)

    val lan = ProviderUrlValidator.validate("http://192.168.1.10:1234/v1")
    assertTrue(lan.ok)
    assertEquals(NetworkLocality.PRIVATE_NETWORK, lan.url!!.locality)

    assertTrue(ProviderUrlValidator.validate("http://10.0.0.5:8080").ok)
  }

  @Test
  fun rejectsCleartextPublicUnlessExplicitlyAllowed() {
    val rejected = ProviderUrlValidator.validate("http://api.example.com/v1")
    assertFalse(rejected.ok)
    assertEquals(ProviderUrlValidator.Outcome.CLEARTEXT_PUBLIC, rejected.outcome)
    assertNull(rejected.url)
    assertNotNull(rejected.message)

    val allowed = ProviderUrlValidator.validate("http://api.example.com/v1", allowCleartextPublic = true)
    assertTrue(allowed.ok)
    assertEquals(ProviderUrlValidator.Outcome.OK, allowed.outcome)
    assertEquals(NetworkLocality.PUBLIC, allowed.url!!.locality)
  }

  @Test
  fun rejectsBlankMalformedAndUnsupportedSchemes() {
    val blank = ProviderUrlValidator.validate("   ")
    assertFalse(blank.ok)
    assertEquals(ProviderUrlValidator.Outcome.BLANK, blank.outcome)
    assertEquals(ProviderUrlValidator.Outcome.BLANK, ProviderUrlValidator.validate(null).outcome)

    for (input in listOf("not a url", "http://", "ftp://example.com", "https:///v1")) {
      val result = ProviderUrlValidator.validate(input)
      assertFalse(input, result.ok)
      assertEquals(input, ProviderUrlValidator.Outcome.INVALID, result.outcome)
      assertNotNull(input, result.message)
    }
  }
}
