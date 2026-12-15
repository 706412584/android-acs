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

package com.tom.rv2ide.proot

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxContainerSweepTest {

  @Test
  fun rootfsPathMatchingUsesSeparatorBoundary() {
    assertTrue(LinuxContainer.isSameOrUnderRoot("/linux/ubuntu-26.04", "/linux/ubuntu-26.04"))
    assertTrue(
        LinuxContainer.isSameOrUnderRoot(
            "/linux/ubuntu-26.04/usr/bin/bash",
            "/linux/ubuntu-26.04",
        ))
    assertTrue(
        LinuxContainer.isSameOrUnderRoot(
            "/linux/ubuntu-26.04/bin/sh",
            "/linux/ubuntu-26.04/",
        ))
    // 同级兄弟目录不能被当前 rootfs 的前缀误匹配。
    assertFalse(
        LinuxContainer.isSameOrUnderRoot(
            "/linux/ubuntu-26.04-staging/usr/bin/bash",
            "/linux/ubuntu-26.04",
        ))
    assertFalse(
        LinuxContainer.isSameOrUnderRoot(
            "/linux/ubuntu-26.04-backup/usr/bin/bash",
            "/linux/ubuntu-26.04",
        ))
  }

  @Test
  fun prootExecutableMatchingUsesExactOrBoundaryPath() {
    assertTrue(LinuxContainer.isSameOrUnderRoot("/native/libproot.so", "/native/libproot.so"))
    assertFalse(
        LinuxContainer.isSameOrUnderRoot(
            "/native/libproot.so.bak",
            "/native/libproot.so",
        ))
    assertFalse(LinuxContainer.isSameOrUnderRoot("/anything", ""))
  }
}
