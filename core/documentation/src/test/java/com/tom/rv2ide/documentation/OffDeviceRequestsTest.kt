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

package com.tom.rv2ide.documentation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ported from CodeOnTheGo `documentation/OffDeviceRequestsTest.kt` (GPL-3.0), pure-JVM cases:
 * which URLs [OffDeviceRequests] keeps from leaving the device. A documentation page that reaches
 * the internet is a critical bug, so the cases below lean on the shapes that could slip past a
 * host check: userinfo, look-alike hosts, case, and URLs that do not parse.
 */
class OffDeviceRequestsTest {

  @Test
  fun theDeviceItselfIsOnTheDevice() {
    for (url in
        listOf(
            "http://localhost:6174/i/index.html",
            "http://localhost/",
            "HTTP://LOCALHOST:6174/i/index.html",
            "https://localhost:8443/x",
            "http://127.0.0.1:6174/x",
            "http://127.10.20.30/x",
            "http://[::1]:6174/x",
        )) {
      assertFalse(url, OffDeviceRequests.isOffDevice(url))
    }
  }

  @Test
  fun everyOtherHostIsOffTheDevice() {
    for (url in
        listOf(
            "https://fonts.googleapis.com/css?family=Roboto:400,700",
            "https://www.youtube.com/embed/abc",
            "https://developer.android.com/static/images/x.png",
            "HTTPS://KOTL.IN/x",
            "http://192.168.1.10:6174/x",
            "http://10.0.2.2:6174/x",
            "http://[2001:db8::1]/x",
        )) {
      assertTrue(url, OffDeviceRequests.isOffDevice(url))
    }
  }

  @Test
  fun aHostThatOnlyMentionsLocalhostIsOffTheDevice() {
    for (url in
        listOf(
            "http://localhost.example.com/",
            "http://example-localhost/",
            "http://localhost@example.com/",
            "http://localhost:6174@example.com/",
            "http://example.com/?next=http://localhost:6174/",
            "http://example.com/#localhost",
            "http://127.0.0.1.example.com/",
            // Chromium ends the authority at a backslash, so the host is evil.com.
            "http://evil.com\\@localhost/",
        )) {
      assertTrue(url, OffDeviceRequests.isOffDevice(url))
    }
  }

  @Test
  fun anHttpUrlThatCannotBeReadIsTreatedAsOffTheDevice() {
    for (url in
        listOf(
            "http://exa mple.com/",
            "HTTP://exa mple.com/",
            "https://example.com/a b",
            "http:///no-host",
            "https:",
        )) {
      assertTrue(url, OffDeviceRequests.isOffDevice(url))
    }
  }

  @Test
  fun spacesAroundAUrlDoNotHideItsHost() {
    assertTrue(OffDeviceRequests.isOffDevice(" http://evil.com/x|y"))
    assertTrue(OffDeviceRequests.isOffDevice("\thttps://evil.com/\n"))
    assertTrue(OffDeviceRequests.isOffDevice("http\n://evil.com/x"))
    assertTrue(OffDeviceRequests.isOffDevice("ht\ttp://evil.com/x"))
    assertTrue(OffDeviceRequests.isOffDevice("https\r\n://evil.com/x"))
    assertFalse(OffDeviceRequests.isOffDevice(" http://localhost:6174/x|y "))
  }

  @Test
  fun aLocalUrlThatJavaNetUriRejectsIsStillOnTheDevice() {
    for (url in
        listOf(
            "http://localhost:6174/i/x.html?a=1|2",
            "http://localhost:6174/i/%zz.html",
            "http://127.0.0.1:6174/p.html#b|c",
            "http://[::1]:6174/q.html?{y}",
        )) {
      assertFalse(url, OffDeviceRequests.isOffDevice(url))
    }
    assertTrue(OffDeviceRequests.isOffDevice("http://example.com/i/x.html?a=1|2"))
    assertTrue(OffDeviceRequests.isOffDevice("http://localhost@example.com/%zz"))
    assertTrue(OffDeviceRequests.isOffDevice("http://[2001:db8::1]/x|y"))
    // The @ is in the query, not the authority: the host is evil.com.
    assertTrue(OffDeviceRequests.isOffDevice("http://evil.com/x|y?u=a@localhost:1"))
  }

  @Test
  fun otherSchemesNeverLeaveTheDevice() {
    for (url in
        listOf(
            "file:///android_asset/x.html",
            "data:text/html,<p>hi</p>",
            "about:blank",
            "blob:http://localhost:6174/1234",
            "javascript:void(0)",
            "mailto:someone@example.com",
        )) {
      assertFalse(url, OffDeviceRequests.isOffDevice(url))
    }
  }
}
