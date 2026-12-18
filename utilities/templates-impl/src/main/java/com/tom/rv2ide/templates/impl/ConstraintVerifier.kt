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

package com.tom.rv2ide.templates.impl

import androidx.annotation.StringRes
import com.tom.rv2ide.app.BaseApplication
import com.tom.rv2ide.templates.ParameterConstraint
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
import com.tom.rv2ide.templates.base.util.isValidModuleName
import com.tom.rv2ide.templates.impl.R.string
import com.tom.rv2ide.utils.AndroidUtils
import java.io.File
import jdkx.lang.model.SourceVersion

/**
 * Verifies constraint for text field widget.
 *
 * @author Akash Yadav
 */
object ConstraintVerifier {

  /**
   * Checks whether the given input is valid against the given constraints.
   *
   * @see verify
   */
  @JvmOverloads
  fun isValid(
      input: String,
      constraints: List<ParameterConstraint>,
      otherValues: Collection<String> = emptyList(),
  ): Boolean = verify(input, constraints, otherValues) == null

  /**
   * Verify the input against the given constraints.
   *
   * @param input The input to verify.
   * @param constraints The constraints to verify against.
   * @param otherValues Values already used elsewhere; [UNIQUE] checks the input against these.
   *   When empty, [UNIQUE] is treated as satisfied (there is nothing to collide with).
   * @return The error message if the validation fails, `null` otherwise.
   */
  @JvmOverloads
  fun verify(
      input: String,
      constraints: List<ParameterConstraint>,
      otherValues: Collection<String> = emptyList(),
  ): String? {
    var err: String?
    for (constraint in constraints) {
      err =
          when (constraint) {
            UNIQUE -> checkUnique(input, otherValues)
            NONEMPTY -> checkNotEmpty(input)
            PACKAGE -> validatePackageName(input)
            CLASS -> validateClassName(input)
            CLASS_NAME -> validateSimpleName(input)
            MODULE_NAME -> validateModuleName(input)
            LAYOUT -> validateLayoutName(input)
            EXISTS -> checKFileExists(input)
            FILE -> checkIsFile(input)
            DIRECTORY -> checkIsDirectory(input)
            else -> throw IllegalArgumentException("Unsupported parameter constraint '$constraint'")
          }

      if (err != null) {
        return err
      }
    }
    return null
  }

  private fun checkUnique(input: String, otherValues: Collection<String>): String? {
    if (otherValues.any { it == input }) {
      return message(string.msg_value_not_unique)
    }
    return null
  }

  private fun message(
      @StringRes resId: Int,
      vararg args: Any?,
  ): String {
    // BaseApplication is not initialized in pure-JVM unit tests; fall back to a stable message
    // so validation logic remains testable without Android.
    val app = BaseApplication.getBaseInstance() ?: return "res:$resId"
    return if (args.isEmpty()) app.getString(resId) else app.getString(resId, *args)
  }

  private fun validatePackageName(input: String): String? {
    if (BaseApplication.getBaseInstance() != null) {
      AndroidUtils.validatePackageName(input)?.let { return it }
    }

    if (SourceVersion.isName(input)) {
      return null
    }

    return message(string.msg_package_is_not_valid)
  }

  private fun validateLayoutName(input: String): String? {
    if (input.isBlank()) {
      return message(string.msg_value_empty)
    }

    // Allow only lowecase letters with digits and underscores
    if (input.matches(Regex("[a-z][a-z0-9_]+"))) {
      return null
    }

    return message(string.msg_invalid_layout_name)
  }

  private fun checkIsDirectory(input: String): String? {
    checKFileExists(input)?.let { return it }

    val file = File(input)
    if (file.isDirectory) {
      return null
    }

    return message(string.msg_path_must_be_dir)
  }

  private fun checkIsFile(input: String): String? {
    checKFileExists(input)?.let { return it }

    val file = File(input)
    if (file.isFile) {
      return null
    }

    return message(string.msg_path_must_be_file)
  }

  private fun checKFileExists(input: String): String? {
    val file = File(input)
    if (file.exists()) {
      return null
    }

    return message(string.msg_file_not_exist)
  }

  private fun checkNotEmpty(input: String): String? {
    if (input.isNotBlank()) {
      return null
    }

    return message(string.msg_value_empty)
  }

  private fun validateModuleName(input: String): String? {
    if (isValidModuleName(input)) {
      return null
    }

    return message(string.msg_invalid_module_name)
  }

  private fun validateClassName(name: String): String? {
    if (!name.contains('.')) {
      return validateSimpleName(name)
    }

    val pck = name.substring(0, name.lastIndexOf('.'))
    var err: String? = null
    if (pck.contains('.')) {
      err = validatePackageName(pck)
    } else {
      if (!SourceVersion.isIdentifier(pck) || SourceVersion.isKeyword(pck)) {
        err = message(string.msg_package_is_not_valid)
      }
    }

    if (err != null) {
      return err
    }

    return validateSimpleName(name.substring(name.lastIndexOf('.') + 1))
  }

  private fun validateSimpleName(name: String): String? {
    if (SourceVersion.isKeyword(name) || !SourceVersion.isIdentifier(name)) {
      return message(string.msg_classname_with_keywords)
    }
    return null
  }
}
