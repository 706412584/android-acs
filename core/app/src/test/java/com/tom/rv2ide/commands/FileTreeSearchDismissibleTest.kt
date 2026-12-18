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
package com.tom.rv2ide.commands

import com.tom.rv2ide.actions.sidebar.FileTreeSidebarAction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 要求：文件树搜索条目只在“抽屉打开在文件树且搜索打开”时显示；关闭只关搜索。
 */
class FileTreeSearchDismissibleTest {

  private class FakeSidebarNavigator(var openOn: String?) : SidebarNavigator {
    override fun hasDestination(destination: String): Boolean = true

    override fun isOpenOn(destination: String): Boolean = openOn == destination

    override fun open(destination: String) {
      openOn = destination
    }

    override fun close() {
      openOn = null
    }
  }

  private class FakeFileSearchController(override var isSearchOpen: Boolean) :
      FileSearchController {
    var closes = 0

    override fun openSearch() {
      isSearchOpen = true
    }

    override fun closeSearch() {
      closes++
      isSearchOpen = false
    }
  }

  @Test
  fun showingOnlyWhenDrawerOnFileTreeAndSearchOpen() {
    val search = FakeFileSearchController(isSearchOpen = true)

    assertTrue(
        FileTreeSearchDismissible(
                FakeSidebarNavigator(FileTreeSidebarAction.ID),
                search,
            )
            .isShowing)

    assertFalse(
        FileTreeSearchDismissible(FakeSidebarNavigator(null), search).isShowing)
    assertFalse(
        FileTreeSearchDismissible(
                FakeSidebarNavigator(FileTreeSidebarAction.ID),
                FakeFileSearchController(isSearchOpen = false),
            )
            .isShowing)
  }

  @Test
  fun dismissClosesOnlySearch() {
    val navigator = FakeSidebarNavigator(FileTreeSidebarAction.ID)
    val search = FakeFileSearchController(isSearchOpen = true)
    val dismissible = FileTreeSearchDismissible(navigator, search)

    dismissible.dismiss()

    assertTrue(search.closes == 1)
    assertFalse(search.isSearchOpen)
    assertTrue(navigator.isOpenOn(FileTreeSidebarAction.ID))
  }
}
