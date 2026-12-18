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

package com.tom.rv2ide.plugins.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** build-logic 自测：ELF 魔数与 ABI 解析。 */
class ELFUtilsTest {

  @Test
  fun detectsElfMagic() {
    assertTrue(ELFUtils.isElf(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01)))
    assertFalse(ELFUtils.isElf(byteArrayOf(0x7F, 0x45, 0x4C)))
    assertFalse(ELFUtils.isElf(byteArrayOf(0x7F, 0x45, 0x4C, 0x47)))
  }

  @Test
  fun resolvesAbiFromHeader() {
    fun header(machine: Byte): ByteArray =
      ByteArray(20).also {
        it[0] = 0x7F
        it[1] = 0x45
        it[2] = 0x4C
        it[3] = 0x46
        it[18] = machine
      }

    assertEquals(ELFUtils.ElfAbi.AARCH64, ELFUtils.getElfAbi(header(0xB7.toByte()).inputStream()))
    assertEquals(ELFUtils.ElfAbi.ARMV7, ELFUtils.getElfAbi(header(0x28.toByte()).inputStream()))
    assertEquals(ELFUtils.ElfAbi.X86_64, ELFUtils.getElfAbi(header(0x3E.toByte()).inputStream()))
    assertNull(ELFUtils.getElfAbi(header(0x01.toByte()).inputStream()))
    assertNull(ELFUtils.getElfAbi(ByteArray(10).inputStream()))

    assertEquals(ELFUtils.ElfAbi.AARCH64, ELFUtils.ElfAbi.forName("arm64-v8a"))
    assertNull(ELFUtils.ElfAbi.forName("mips"))
  }
}
