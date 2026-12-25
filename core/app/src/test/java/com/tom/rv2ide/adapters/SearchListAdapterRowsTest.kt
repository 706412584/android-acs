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
package com.tom.rv2ide.adapters

import com.tom.rv2ide.models.Range
import com.tom.rv2ide.models.SearchResult
import java.io.File
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchResult
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 01 P2：插件搜索分区转换为 SearchListAdapter 行（内置分组在前、分区在后）。 */
class SearchListAdapterRowsTest {

  @Test
  fun appendsPluginSectionsAfterBuiltinGroupsAndConvertsRanges() {
    val builtinFile = File("/tmp/builtin.kt")
    val pluginFile = File("/tmp/plugin.py")
    val builtin =
        SearchResult(Range.pointRange(0, 0), builtinFile, "line", "match")
    val section =
        ProjectSearchSection(
            "Demo Plugin",
            listOf(
                ProjectSearchResult(
                    file = pluginFile,
                    linePreview = "def match():",
                    matchText = "match",
                    startLine = 2,
                    startColumn = 4,
                    endLine = 2,
                    endColumn = 9,
                ),
                ProjectSearchResult(
                    file = pluginFile,
                    linePreview = "return match",
                    matchText = "match",
                    startLine = 4,
                    startColumn = 7,
                    endLine = 4,
                    endColumn = 12,
                ),
            ),
        )

    val rows =
        SearchListAdapter.buildRows(
            mapOf(builtinFile to listOf(builtin)),
            listOf(builtinFile),
            listOf(section),
        )

    assertEquals(3, rows.size)
    assertTrue(rows[0] is SearchListAdapter.Row.FileGroup)
    assertEquals("Demo Plugin", (rows[1] as SearchListAdapter.Row.SectionHeader).title)
    val group = rows[2] as SearchListAdapter.Row.FileGroup
    assertEquals(pluginFile, group.file)
    assertEquals(2, group.matches.size)
    assertEquals(2, group.matches[0].start.line)
    assertEquals(4, group.matches[0].start.column)
    assertEquals(2, group.matches[0].end.line)
    assertEquals(9, group.matches[0].end.column)
    assertEquals("def match():", group.matches[0].line)
  }

  @Test
  fun emptyPluginSectionIsSkipped() {
    val builtinFile = File("/tmp/a.kt")
    val rows =
        SearchListAdapter.buildRows(
            emptyMap(),
            listOf(builtinFile),
            listOf(ProjectSearchSection("Empty", emptyList())),
        )
    assertEquals(1, rows.size)
    assertTrue(rows[0] is SearchListAdapter.Row.FileGroup)
  }

  @Test
  fun invertedPluginRangeIsNormalized() {
    val pluginFile = File("/tmp/bad.py")
    val section =
        ProjectSearchSection(
            "Bad Range",
            listOf(
                ProjectSearchResult(
                    file = pluginFile,
                    linePreview = "text",
                    matchText = "m",
                    startLine = 3,
                    startColumn = 10,
                    endLine = 3,
                    endColumn = 2,
                )
            ),
        )
    val rows = SearchListAdapter.buildRows(emptyMap(), emptyList(), listOf(section))
    val group = rows[1] as SearchListAdapter.Row.FileGroup
    val range = group.matches.single()
    assertEquals(3, range.start.line)
    assertEquals(10, range.start.column)
    assertEquals(3, range.end.line)
    assertEquals(10, range.end.column)
  }
}
