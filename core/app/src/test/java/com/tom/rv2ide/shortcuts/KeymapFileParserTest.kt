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
package com.tom.rv2ide.shortcuts

import android.view.KeyEvent
import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArgumentSchema
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandParameter
import com.tom.rv2ide.actions.commands.CommandParameterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeymapFileParserTest {

  private class FakeCommand(
      override val id: String,
      override val argumentSchema: CommandArgumentSchema,
  ) : Command {
    override val title = id

    override fun isEnabled(context: CommandContext, arguments: CommandArguments) = true

    override fun run(context: CommandContext, arguments: CommandArguments) = Unit
  }

  private val tabSchema =
      CommandArgumentSchema(
          listOf(
              CommandParameter(
                  "tab",
                  CommandParameterType.OneOf(setOf("buildOutput")),
                  isRequired = true,
              ),
          ),
      )

  private fun parserResolving(schema: CommandArgumentSchema?) =
      KeymapFileParser { id -> schema?.let { FakeCommand(id, it) } }

  private fun parse(
      json: String,
      parser: KeymapFileParser = parserResolving(null),
  ) = parser.parse(json, "user")

  private fun fileWith(entry: String) = """{"version":1,"bindings":[$entry]}"""

  private fun ctrl(code: Int) =
      Keystroke(code, KeyModifiers(ctrl = true, shift = false, alt = false, meta = false))

  private fun sequenceOf(stroke: Keystroke) = KeySequence(listOf(stroke))

  private fun KeymapParseResult.onlyAdd(): KeymapEntry.Add {
    assertTrue(problems.isEmpty())
    return layer.entries.single() as KeymapEntry.Add
  }

  private fun assertSkippedAtZero(entry: String) {
    val result = parse(fileWith(entry))
    assertTrue(result.layer.entries.isEmpty())
    assertEquals(1, result.problems.size)
    assertEquals(0, result.problems[0].entryIndex)
  }

  @Test
  fun parsesAddEntry() {
    val result =
        parse(fileWith("""{"key":"ctrl+shift+e","command":"c","when":["editor"],"inTextInput":true}"""))

    val binding = result.onlyAdd().binding
    val stroke =
        Keystroke(KeyEvent.KEYCODE_E, KeyModifiers(ctrl = true, shift = true, alt = false, meta = false))
    assertEquals(sequenceOf(stroke), binding.sequence)
    assertEquals("c", binding.target)
    assertEquals(setOf(ShortcutContext.EDITOR), binding.contexts)
    assertTrue(binding.firesInTextInput)
    assertTrue(result.problems.isEmpty())
    assertEquals("user", result.layer.name)
  }

  @Test
  fun keyNamesAreCaseInsensitive() {
    val upper = parse(fileWith("""{"key":"Ctrl+Shift+E","command":"c"}""")).onlyAdd().binding.sequence
    val lower = parse(fileWith("""{"key":"ctrl+shift+e","command":"c"}""")).onlyAdd().binding.sequence
    val escape = parse(fileWith("""{"key":"ESCAPE","command":"c"}""")).onlyAdd().binding.sequence

    assertEquals(lower, upper)
    assertEquals(sequenceOf(Keystroke(KeyEvent.KEYCODE_ESCAPE, KeyModifiers.NONE)), escape)
  }

  @Test
  fun defaultWhenIsGlobalForAdd() {
    val binding = parse(fileWith("""{"key":"ctrl+e","command":"c"}""")).onlyAdd().binding

    assertEquals(setOf(ShortcutContext.APP_GLOBAL), binding.contexts)
    assertTrue(!binding.firesInTextInput)
  }

  @Test
  fun contextNamesMapToContexts() {
    val binding =
        parse(fileWith("""{"key":"ctrl+e","command":"c","when":["global","main","editor","modal"]}"""))
            .onlyAdd()
            .binding

    assertEquals(ShortcutContext.entries.toSet(), binding.contexts)
  }

  @Test
  fun removalWithoutWhenIsEveryContext() {
    val result = parse(fileWith("""{"key":"ctrl+e","command":"-c"}"""))

    assertEquals(
        listOf<KeymapEntry>(KeymapEntry.Remove(sequenceOf(ctrl(KeyEvent.KEYCODE_E)), "c", null)),
        result.layer.entries,
    )
  }

  @Test
  fun removalWithWhenKeepsContexts() {
    val result = parse(fileWith("""{"key":"ctrl+e","command":"-c","when":["main"]}"""))

    assertEquals(
        listOf<KeymapEntry>(
            KeymapEntry.Remove(
                sequenceOf(ctrl(KeyEvent.KEYCODE_E)),
                "c",
                setOf(ShortcutContext.MAIN),
            ),
        ),
        result.layer.entries,
    )
  }

  @Test
  fun unknownVersionRejectsWholeFile() {
    val result = parse("""{"version":2,"bindings":[]}""")

    assertTrue(result.layer.entries.isEmpty())
    assertEquals(1, result.problems.size)
    assertNull(result.problems[0].entryIndex)
  }

  @Test
  fun malformedJsonRejectsWholeFile() {
    val result = parse("{")

    assertTrue(result.layer.entries.isEmpty())
    assertEquals(1, result.problems.size)
    assertNull(result.problems[0].entryIndex)
  }

  @Test
  fun missingBindingsArrayRejectsWholeFile() {
    val result = parse("""{"version":1}""")

    assertTrue(result.layer.entries.isEmpty())
    assertNull(result.problems.single().entryIndex)
  }

  @Test
  fun invalidEntryIsSkippedOthersApply() {
    val result =
        parse(
            """{"version":1,"bindings":[
                {"key":"ctrl+nokey","command":"c"},
                {"key":"ctrl+e","command":"c"}
            ]}""",
        )

    assertEquals(1, result.layer.entries.size)
    assertEquals(1, result.problems.size)
    assertEquals(0, result.problems[0].entryIndex)
    assertEquals("unknown key name \"nokey\"", result.problems[0].message)
  }

  @Test
  fun missingKeyIsSkipped() = assertSkippedAtZero("""{"command":"c"}""")

  @Test
  fun missingCommandIsSkipped() = assertSkippedAtZero("""{"key":"ctrl+e"}""")

  @Test
  fun unknownContextIsSkipped() {
    assertSkippedAtZero("""{"key":"ctrl+e","command":"c","when":["bogus"]}""")
  }

  @Test
  fun nonArrayWhenIsSkipped() =
      assertSkippedAtZero("""{"key":"ctrl+e","command":"c","when":"editor"}""")

  @Test
  fun nonBooleanInTextInputIsSkipped() {
    assertSkippedAtZero("""{"key":"ctrl+e","command":"c","inTextInput":"yes"}""")
  }

  @Test
  fun digitKeyNamesResolveToDigitKeys() {
    val binding = parse(fileWith("""{"key":"alt+1","command":"c"}""")).onlyAdd().binding

    val altOnly = KeyModifiers(ctrl = false, shift = false, alt = true, meta = false)
    assertEquals(sequenceOf(Keystroke(KeyEvent.KEYCODE_1, altOnly)), binding.sequence)
  }

  @Test
  fun unknownNumericKeyNameIsSkipped() = assertSkippedAtZero("""{"key":"ctrl+99","command":"c"}""")

  @Test
  fun keySequenceIsSkipped() {
    val result = parse(fileWith("""{"key":"ctrl+k ctrl+s","command":"c"}"""))

    assertTrue(result.layer.entries.isEmpty())
    assertTrue(result.problems.single().message.contains("key sequences are not supported yet"))
  }

  @Test
  fun argsValidatedWhenCommandResolves() {
    val result =
        parse(
            fileWith("""{"key":"ctrl+e","command":"c","args":{"tab":"filetre"}}"""),
            parserResolving(tabSchema),
        )

    assertTrue(result.layer.entries.isEmpty())
    assertEquals(0, result.problems.single().entryIndex)
  }

  @Test
  fun validArgsAreKeptRaw() {
    val result =
        parse(
            fileWith("""{"key":"ctrl+e","command":"c","args":{"tab":"buildOutput"}}"""),
            parserResolving(tabSchema),
        )

    assertEquals(mapOf("tab" to "buildOutput"), result.onlyAdd().binding.rawArguments)
    assertTrue(result.problems.isEmpty())
  }

  @Test
  fun argsOnActionAreInvalid() {
    val result =
        parse(
            fileWith("""{"key":"ctrl+e","command":"c","args":{"x":1}}"""),
            parserResolving(CommandArgumentSchema.NONE),
        )

    assertTrue(result.layer.entries.isEmpty())
    assertEquals(0, result.problems.single().entryIndex)
  }

  @Test
  fun unresolvedCommandIsKept() {
    val result =
        parse(fileWith("""{"key":"ctrl+e","command":"c","args":{"n":1,"s":"x","b":true}}"""))

    assertEquals(
        mapOf("n" to 1.0, "s" to "x", "b" to true),
        result.onlyAdd().binding.rawArguments,
    )
    assertTrue(result.problems.isEmpty())
  }

  /** 要求：内置命令先于任何 keymap 加载完成注册，因此未解析的内置 ID 一定是拼写错误。 */
  @Test
  fun unknownBuiltInCommandIdIsReported() {
    val result = parse(fileWith("""{"key":"ctrl+e","command":"ide.command.sidebar.shw"}"""))

    assertTrue(result.layer.entries.isEmpty())
    assertEquals(0, result.problems.single().entryIndex)
    assertEquals("unknown command \"ide.command.sidebar.shw\"", result.problems.single().message)
  }

  /** 要求：未解析的非命令 ID 保留，因为对应 action 或插件可能稍后才注册。 */
  @Test
  fun unresolvedNonCommandIdIsKept() {
    val result = parse(fileWith("""{"key":"ctrl+e","command":"plugin.action.later"}"""))

    assertEquals("plugin.action.later", result.onlyAdd().binding.target)
  }
}
