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
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeymapStoreTest {

  @Rule @JvmField val folder = TemporaryFolder()

  private lateinit var userFile: File

  private val ctrlOnly = KeyModifiers(ctrl = true, shift = false, alt = false, meta = false)
  private val saveStroke = Keystroke(KeyEvent.KEYCODE_S, ctrlOnly)
  private val eStroke = Keystroke(KeyEvent.KEYCODE_E, ctrlOnly)
  private val contexts = setOf(ShortcutContext.APP_GLOBAL)

  private val defaults =
      KeymapLayer(
          "defaults",
          listOf(
              KeymapEntry.Add(
                  Keybinding(KeySequence(listOf(saveStroke)), "default.save", emptyMap(), contexts, true),
              ),
          ),
      )

  @Before
  fun setUp() {
    userFile = File(folder.root, "keybindings.json")
  }

  private fun newStore() = KeymapStore({ userFile }, defaults, KeymapFileParser { null })

  private fun writeFile(content: String, modified: Long) {
    userFile.writeText(content)
    userFile.setLastModified(modified)
  }

  private fun targetsFor(store: KeymapStore, stroke: Keystroke) =
      store.keymap.candidates(stroke, contexts, false).map { it.target }

  private fun bindingFile(key: String, command: String) =
      """{"version":1,"bindings":[{"key":"$key","command":"$command"}]}"""

  @Test
  fun absentFileMeansDefaultsOnly() {
    val store = newStore()

    val report = store.reloadIfChanged()

    assertTrue(report!!.problems.isEmpty())
    assertEquals(listOf("default.save"), targetsFor(store, saveStroke))
  }

  @Test
  fun unknownHomeDefersLoading() {
    val store = KeymapStore({ null }, defaults, KeymapFileParser { null })

    assertNull(store.reloadIfChanged())
    assertEquals(listOf("default.save"), targetsFor(store, saveStroke))
  }

  @Test
  fun loadsOnceHomeBecomesKnown() {
    writeFile(bindingFile("ctrl+s", "user.save"), 1_000L)
    var file: File? = null
    val store = KeymapStore({ file }, defaults, KeymapFileParser { null })
    store.reloadIfChanged()

    file = userFile
    val report = store.reloadIfChanged()

    assertNotNull(report)
    assertEquals(listOf("user.save", "default.save"), targetsFor(store, saveStroke))
  }

  @Test
  fun userBindingOverridesDefault() {
    writeFile(bindingFile("ctrl+s", "user.save"), 1_000L)
    val store = newStore()

    store.reloadIfChanged()

    assertEquals(listOf("user.save", "default.save"), targetsFor(store, saveStroke))
  }

  @Test
  fun malformedFileKeepsDefaults() {
    writeFile("{", 1_000L)
    val store = newStore()

    val report = store.reloadIfChanged()

    assertEquals(1, report!!.problems.size)
    assertEquals(listOf("default.save"), targetsFor(store, saveStroke))
  }

  @Test
  fun unchangedFileIsNotReloaded() {
    writeFile(bindingFile("ctrl+e", "user.e"), 1_000L)
    val store = newStore()
    store.reloadIfChanged()

    assertNull(store.reloadIfChanged())
  }

  @Test
  fun changedFileIsReloaded() {
    writeFile(bindingFile("ctrl+e", "user.e"), 1_000L)
    val store = newStore()
    store.reloadIfChanged()

    writeFile(bindingFile("ctrl+e", "user.other"), 2_000L)
    val report = store.reloadIfChanged()

    assertNotNull(report)
    assertEquals(listOf("user.other"), targetsFor(store, eStroke))
  }

  // 要求：即使编辑后文件的修改时间与长度都不变，也要能识别变化。
  @Test
  fun sameTimeAndLengthEditIsReloaded() {
    writeFile(bindingFile("ctrl+e", "user.a"), 1_000L)
    val store = newStore()
    store.reloadIfChanged()

    writeFile(bindingFile("ctrl+e", "user.b"), 1_000L)
    val report = store.reloadIfChanged()

    assertNotNull(report)
    assertEquals(listOf("user.b"), targetsFor(store, eStroke))
  }

  // 要求：读取失败不能被记为「已加载」，下一次重载必须重试。
  @Test
  fun failedReadIsRetried() {
    // 用目录充当「存在但不可读」的路径，避免依赖 POSIX 权限（Windows 上 setReadable 无效）。
    val unreadable = File(folder.root, "keybindings-dir")
    assertTrue(unreadable.mkdirs())
    var provided: File? = unreadable
    val store = KeymapStore({ provided }, defaults, KeymapFileParser { null })

    val failed = store.reloadIfChanged()
    assertNotNull(failed)
    assertTrue(failed!!.problems.isNotEmpty())

    provided = userFile
    writeFile(bindingFile("ctrl+e", "user.e"), 1_000L)
    val retried = store.reloadIfChanged()

    assertNotNull(retried)
    assertEquals(listOf("user.e"), targetsFor(store, eStroke))
  }

  @Test
  fun fileDeletedRevertsToDefaults() {
    writeFile(bindingFile("ctrl+s", "user.save"), 1_000L)
    val store = newStore()
    store.reloadIfChanged()

    userFile.delete()
    val report = store.reloadIfChanged()

    assertTrue(report!!.problems.isEmpty())
    assertEquals(listOf("default.save"), targetsFor(store, saveStroke))
  }
}
