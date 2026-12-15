/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ubuntuservice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentCatalogTest {

  @Test
  fun builtInsCoverCommonServicesAndRuntimes() {
    val ids = ComponentCatalog.builtIns().map { it.id }.toSet()
    for (expected in
        listOf(
            "nginx",
            "php-fpm",
            "python3",
            "nodejs",
            "go",
            "rust",
            "jdk",
            "redis",
            "mariadb",
            "postgresql",
            "memcached",
            "composer",
            "devtools",
            "sqlite3",
        )) {
      assertTrue("缺少组件 $expected", expected in ids)
    }
    val all = ComponentCatalog.builtIns()
    assertTrue(all.size >= 12)
    for (component in all) {
      assertTrue(component.title.isNotBlank())
      assertTrue(component.description.isNotBlank())
      assertTrue(component.packages.isNotEmpty())
      for (pkg in component.packages) {
        assertTrue("非法包名 $pkg", ComponentCatalog.isValidPackageName(pkg))
      }
    }
    assertEquals("nginx", ComponentCatalog.find("nginx")?.id)
    assertNull(ComponentCatalog.find("not-a-component"))
  }

  @Test
  fun parseInstalledReadsDpkgStatus() {
    val status =
        """
        Package: base-files
        Status: install ok installed
        Architecture: arm64

        Package: nginx
        Status: install ok installed
        Architecture: arm64

        Package: libcurl4t64:arm64
        Status: install ok installed

        Package: old-config
        Status: deinstall ok config-files

        Package: pinned-pkg
        Status: hold ok installed
        """
            .trimIndent()
    val installed = ComponentCatalog.parseInstalled(status)
    assertTrue("base-files" in installed)
    assertTrue("nginx" in installed)
    assertTrue("libcurl4t64" in installed)
    assertTrue("libcurl4t64:arm64" in installed)
    assertTrue("pinned-pkg" in installed)
    assertFalse("old-config" in installed)
    assertTrue(ComponentCatalog.find("nginx")!!.isInstalled(installed))
    assertFalse(ComponentCatalog.find("redis")!!.isInstalled(installed))
  }

  @Test
  fun parsePackageInputAcceptsListAndRejectsInjection() {
    assertEquals(listOf("nginx", "redis-server"), ComponentCatalog.parsePackageInput(" nginx, redis-server "))
    assertEquals(listOf("python3-pip"), ComponentCatalog.parsePackageInput("python3-pip"))
    assertEquals(listOf("git", "curl"), ComponentCatalog.parsePackageInput("git， curl, git"))
    assertNull(ComponentCatalog.parsePackageInput(null))
    assertNull(ComponentCatalog.parsePackageInput("  "))
    assertNull(ComponentCatalog.parsePackageInput("--option"))
    assertNull(ComponentCatalog.parsePackageInput("nginx;rm -rf /"))
    assertEquals(listOf("nginx", "redis"), ComponentCatalog.parsePackageInput("nginx\nredis"))
    assertNull(ComponentCatalog.parsePackageInput((1..31).joinToString(" ") { "p$it" }))
  }

  @Test
  fun installScriptUsesAptAndPreventsServiceStart() {
    val script = ComponentCatalog.installScript(listOf("nginx", "jq"))
    assertTrue(script.contains("DEBIAN_FRONTEND=noninteractive"))
    assertTrue(script.contains("policy-rc.d"))
    assertTrue(script.contains("exit 101"))
    assertTrue(script.contains("99-acs-network"))
    assertTrue(script.contains("Acquire::ForceIPv4"))
    assertTrue(script.contains("setup_apt_mirror"))
    assertTrue(script.contains("dpkg --configure -a"))
    assertTrue(script.contains("apt-get -f install -y"))
    assertTrue(script.contains("apt-get update"))
    assertTrue(script.contains("apt-get install -y --no-install-recommends 'nginx' 'jq'"))
    assertTrue(script.contains("ACS_APT_MIRRORS"))
    assertTrue(script.contains("mirrors.aliyun.com"))
    assertTrue(script.contains("ports.ubuntu.com"))
    assertTrue(script.contains("acs-apt.lock"))
  }

  @Test
  fun uninstallScriptRemovesQuotedPackagesWithSelfRepair() {
    val script = ComponentCatalog.uninstallScript(listOf("redis-server"))
    assertTrue(script.contains("dpkg --configure -a"))
    assertTrue(script.contains("apt-get -f install -y"))
    assertTrue(script.contains("apt-get remove --autoremove -y 'redis-server'"))
    assertTrue(script.contains("acs-apt.lock"))
  }

  @Test
  fun builtInComponentsNeverUninstallBaseRuntimePackages() {
    for (component in ComponentCatalog.builtIns()) {
      for (pkg in component.packages) {
        assertFalse(
            "组件 ${component.id} 不应包含基础运行时包 $pkg",
            pkg in ComponentCatalog.BASE_RUNTIME_PACKAGES,
        )
      }
    }
  }

  @Test
  fun shellQuoteEscapesSingleQuotes() {
    assertEquals("'a'\\''b'", ComponentCatalog.shellQuote("a'b"))
  }

  @Test
  fun invalidPackageListIsRejected() {
    var failed = false
    try {
      ComponentCatalog.installScript(emptyList())
    } catch (_: IllegalArgumentException) {
      failed = true
    }
    assertTrue(failed)

    failed = false
    try {
      ComponentCatalog.installScript(listOf("-o", "X=1"))
    } catch (_: IllegalArgumentException) {
      failed = true
    }
    assertTrue(failed)
    assertNotNull(ComponentCatalog.installScript(listOf("nginx")))
  }
}
