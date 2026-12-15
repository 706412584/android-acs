/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.utils

import com.tom.rv2ide.proot.ContainerScripts
import com.tom.rv2ide.ubuntu.UbuntuComponentCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UbuntuBaseToolsTest {
  @get:Rule val tmp = TemporaryFolder()
  private val packages = ContainerScripts.BASE_PACKAGES.split(' ')

  private fun writeStatus(root: File, names: List<String>, pip: String = "install ok installed") {
    val status = File(root, "var/lib/dpkg/status")
    status.parentFile!!.mkdirs()
    status.writeText(names.joinToString("\n\n") {
      val state = if (it == "python3-pip") pip else "install ok installed"
      "Package: $it\nStatus: $state"
    })
  }

  private fun state(root: File) = UbuntuEnvironment.baseToolsState(root, UbuntuComponentCatalog.builtIns())

  @Test
  fun installedStateTracksDpkgNotPreviousAction() {
    val root = tmp.newFolder("ubuntu")
    assertNull(state(root))
    writeStatus(root, emptyList())
    assertNull(state(root))
    writeStatus(root, packages - "git")
    assertFalse(state(root)!!.installed)
    writeStatus(root, packages, "install ok unpacked")
    assertFalse(state(root)!!.installed)
    writeStatus(root, packages, "hold ok installed")
    assertTrue(state(root)!!.installed)
    assertFalse("python3-pip" in state(root)!!.removable)
    writeStatus(root, packages, "deinstall ok config-files")
    assertFalse(state(root)!!.installed)
  }

  @Test
  fun removalIsScopedToConfirmedRootfsAndExcludesSharedPackages() {
    val first = tmp.newFolder("first")
    val second = tmp.newFolder("second")
    writeStatus(first, packages)
    writeStatus(second, packages)
    val original = state(first)!!
    assertNotEquals(original, state(second))
    assertEquals(listOf("curl", "wget", "git", "xz-utils", "iputils-ping", "python3-pip"), original.removable)
    writeStatus(first, packages + listOf("jq", "ripgrep", "python3", "python3-venv"))
    val shared = state(first)!!
    assertNotEquals(original, shared)
    assertEquals(listOf("xz-utils", "iputils-ping"), shared.removable)
    writeStatus(first, packages - shared.removable.toSet())
    assertFalse(state(first)!!.installed)
    assertTrue(state(second)!!.installed)
  }
}
