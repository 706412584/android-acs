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
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl

import com.tom.rv2ide.templates.ParameterConstraint.CLASS
import com.tom.rv2ide.templates.ParameterConstraint.CLASS_NAME
import com.tom.rv2ide.templates.ParameterConstraint.DIRECTORY
import com.tom.rv2ide.templates.ParameterConstraint.EXISTS
import com.tom.rv2ide.templates.ParameterConstraint.FILE
import com.tom.rv2ide.templates.ParameterConstraint.LAYOUT
import com.tom.rv2ide.templates.ParameterConstraint.MODULE_NAME
import com.tom.rv2ide.templates.ParameterConstraint.NONEMPTY
import com.tom.rv2ide.templates.ParameterConstraint.PACKAGE
import com.tom.rv2ide.templates.ParameterConstraint.UNIQUE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM tests for [ConstraintVerifier]. `BaseApplication` is not initialized on the JVM, so
 * Android-only package validation is skipped and messages fall back to a stable placeholder.
 */
class ConstraintVerifierTest {

  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun `nonempty and package constraints`() {
    assertTrue(ConstraintVerifier.isValid("app", listOf(NONEMPTY)))
    assertFalse(ConstraintVerifier.isValid("   ", listOf(NONEMPTY)))
    assertTrue(ConstraintVerifier.isValid("com.example.app", listOf(PACKAGE)))
    assertFalse(ConstraintVerifier.isValid("123.bad", listOf(PACKAGE)))
  }

  @Test
  fun `class and class name constraints`() {
    assertTrue(ConstraintVerifier.isValid("MainActivity", listOf(CLASS_NAME)))
    assertTrue(ConstraintVerifier.isValid("com.example.MainActivity", listOf(CLASS)))
    assertFalse(ConstraintVerifier.isValid("class", listOf(CLASS_NAME)))
    assertFalse(ConstraintVerifier.isValid("com.example.class", listOf(CLASS)))
  }

  @Test
  fun `module name and layout constraints`() {
    assertTrue(ConstraintVerifier.isValid(":app", listOf(MODULE_NAME)))
    assertFalse(ConstraintVerifier.isValid("app", listOf(MODULE_NAME)))
    assertTrue(ConstraintVerifier.isValid("activity_main", listOf(LAYOUT)))
    assertFalse(ConstraintVerifier.isValid("Activity", listOf(LAYOUT)))
  }

  @Test
  fun `file directory and exists constraints`() {
    val dir = tmp.newFolder("dir")
    val file = tmp.newFile("file.txt")

    assertTrue(ConstraintVerifier.isValid(dir.absolutePath, listOf(DIRECTORY, EXISTS)))
    assertFalse(ConstraintVerifier.isValid(file.absolutePath, listOf(DIRECTORY)))
    assertTrue(ConstraintVerifier.isValid(file.absolutePath, listOf(FILE, EXISTS)))
    assertFalse(ConstraintVerifier.isValid(dir.absolutePath, listOf(FILE)))
    assertFalse(
        ConstraintVerifier.isValid(
            java.io.File(dir, "missing").absolutePath,
            listOf(EXISTS),
        ),
    )
  }

  @Test
  fun `unique constraint checks against other values explicitly`() {
    // Without other values there is nothing to collide with.
    assertNull(ConstraintVerifier.verify("app", listOf(UNIQUE)))
    assertTrue(ConstraintVerifier.isValid("app", listOf(UNIQUE)))

    assertNull(ConstraintVerifier.verify("app", listOf(UNIQUE), listOf("other")))
    assertNotNull(ConstraintVerifier.verify("app", listOf(UNIQUE), listOf("app", "other")))
    assertFalse(ConstraintVerifier.isValid("app", listOf(UNIQUE), listOf("app")))
  }
}
