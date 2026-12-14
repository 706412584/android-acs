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

package com.tom.rv2ide.ubuntuservice

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceSpecTest {

  private fun assertIllegalArgument(block: () -> Unit) {
    try {
      block()
    } catch (_: IllegalArgumentException) {
      return
    }
    throw AssertionError("期望抛出 IllegalArgumentException")
  }

  @Test
  fun parseAllFields() {
    val spec =
        ServiceSpec.parse(
            """
            id=my-service
            port=8080
            command=php -S 0.0.0.0:8080 -t /var/www/html
            siteAssetDir=web
            workDir=/srv/www
            """
                .trimIndent())
    assertEquals("my-service", spec.id)
    assertEquals(8080, spec.port)
    assertEquals("php -S 0.0.0.0:8080 -t /var/www/html", spec.command)
    assertEquals("web", spec.siteAssetDir)
    assertEquals("/srv/www", spec.workDir)
    assertEquals("service.properties", ServiceSpec.ASSET_PATH)
  }

  @Test
  fun parseDefaults() {
    val spec = ServiceSpec.parse("port=8000\ncommand=busybox httpd -f -p 8000\n")
    assertEquals("ubuntu-service", spec.id)
    assertEquals(8000, spec.port)
    assertEquals("busybox httpd -f -p 8000", spec.command)
    assertEquals("site", spec.siteAssetDir)
    assertEquals("/var/www/html", spec.workDir)
  }

  @Test
  fun invalidPortRejected() {
    val badPorts = listOf(null, "", "abc", "80", "1023", "65536", "-1")
    for (bad in badPorts) {
      val text = buildString {
        if (bad != null) {
          append("port=$bad\n")
        }
        append("command=true\n")
      }
      assertIllegalArgument { ServiceSpec.parse(text) }
    }
  }

  @Test
  fun blankCommandRejected() {
    assertIllegalArgument { ServiceSpec.parse("port=8080\n") }
    assertIllegalArgument { ServiceSpec.parse("port=8080\ncommand=\n") }
    assertIllegalArgument { ServiceSpec.parse("port=8080\ncommand=   \n") }
  }
}
