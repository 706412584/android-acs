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
package com.tom.rv2ide.actions.commands

import com.tom.rv2ide.actions.commands.CommandArgumentValidation.Invalid
import com.tom.rv2ide.actions.commands.CommandArgumentValidation.Valid
import com.tom.rv2ide.actions.commands.CommandParameterType.Flag
import com.tom.rv2ide.actions.commands.CommandParameterType.OneOf
import com.tom.rv2ide.actions.commands.CommandParameterType.Text
import com.tom.rv2ide.actions.commands.CommandParameterType.WholeNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandArgumentSchemaTest {

  private val schema =
      CommandArgumentSchema(
          listOf(
              CommandParameter("destination", Text, isRequired = true),
              CommandParameter("count", WholeNumber, isRequired = false),
              CommandParameter("tab", OneOf(setOf("buildOutput", "ideLogs")), isRequired = false),
              CommandParameter("wrap", Flag, isRequired = false),
          ),
      )

  @Test
  fun validArgumentsAreReturnedTyped() {
    val result =
        schema.validate(
            mapOf("destination" to "x", "count" to 3.0, "tab" to "ideLogs", "wrap" to true),
        )

    assertTrue(result is Valid)
    val arguments = (result as Valid).arguments
    assertEquals("x", arguments.text("destination"))
    assertEquals(3L, arguments.wholeNumber("count")!!)
    assertEquals("ideLogs", arguments.text("tab"))
    assertEquals(true, arguments.flag("wrap"))
  }

  @Test
  fun missingRequiredArgumentIsInvalid() {
    val result = schema.validate(emptyMap())

    assertTrue(result is Invalid)
    assertTrue((result as Invalid).reason.contains("destination"))
  }

  @Test
  fun unknownArgumentIsInvalid() {
    val result = schema.validate(mapOf("destination" to "x", "bogus" to 1))

    assertTrue(result is Invalid)
    assertTrue((result as Invalid).reason.contains("bogus"))
  }

  @Test
  fun wrongTypeIsInvalid() {
    assertTrue(schema.validate(mapOf("destination" to 5)) is Invalid)
  }

  @Test
  fun fractionalNumberIsNotWhole() {
    val result = schema.validate(mapOf("destination" to "x", "count" to 2.5))

    assertTrue(result is Invalid)
  }

  // 要求：放不进 Long 的整数必须被拒绝，而不是被钳到 Long.MAX_VALUE。
  @Test
  fun wholeNumberBeyondLongRangeIsInvalid() {
    assertTrue(schema.validate(mapOf("destination" to "x", "count" to 1e20)) is Invalid)
    assertTrue(schema.validate(mapOf("destination" to "x", "count" to -1e20)) is Invalid)
    assertTrue(
        schema.validate(mapOf("destination" to "x", "count" to 9.223372036854775807E18))
            is Invalid,
    )
  }

  @Test
  fun longExtremesAreAcceptedExactly() {
    val max = schema.validate(mapOf("destination" to "x", "count" to Long.MAX_VALUE)) as Valid
    val min = schema.validate(mapOf("destination" to "x", "count" to Long.MIN_VALUE.toDouble())) as Valid

    assertEquals(Long.MAX_VALUE, max.arguments.wholeNumber("count")!!)
    assertEquals(Long.MIN_VALUE, min.arguments.wholeNumber("count")!!)
  }

  @Test
  fun valueOutsideOneOfIsInvalid() {
    val result = schema.validate(mapOf("destination" to "x", "tab" to "filetre"))

    assertTrue(result is Invalid)
    assertTrue((result as Invalid).reason.contains("filetre"))
  }

  @Test
  fun noneSchemaRejectsAnyArgument() {
    assertTrue(CommandArgumentSchema.NONE.validate(mapOf("a" to 1)) is Invalid)
    assertTrue(CommandArgumentSchema.NONE.validate(emptyMap()) is Valid)
  }
}
