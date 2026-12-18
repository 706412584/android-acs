/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.actions.build

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The tap's save/sample ordering: `wroteSomething` must be sampled from the dirty state BEFORE
 * the awaited save-all flushes it. Moving the read below the save makes every dirty tap read
 * false - the user is then switched into a STALE proxy app before their build starts.
 */
class QuickBuildActionSaveOrderTest {
  @Test
  fun `the dirty state is sampled before the save-all flushes it`() = runTest {
    // Models the real activity: the save-all clears the modified flag, so a post-save sample
    // can only ever read false.
    var dirty = true

    val wroteSomething =
        QuickBuildAction.sampleDirtyThenSaveAll(
            areFilesModified = { dirty },
            saveAll = { dirty = false },
        )

    assertThat(wroteSomething).isTrue()
    assertThat(dirty).isFalse()
  }

  @Test
  fun `the sample happens exactly once and strictly before the save`() = runTest {
    val order = mutableListOf<String>()

    QuickBuildAction.sampleDirtyThenSaveAll(
        areFilesModified = {
          order += "sample"
          false
        },
        saveAll = { order += "save" },
    )

    assertThat(order).containsExactly("sample", "save").inOrder()
  }

  @Test
  fun `a clean editor still saves - the flush is unconditional`() = runTest {
    var saved = false

    val wroteSomething =
        QuickBuildAction.sampleDirtyThenSaveAll(
            areFilesModified = { false },
            saveAll = { saved = true },
        )

    assertThat(wroteSomething).isFalse()
    assertThat(saved).isTrue()
  }
}
