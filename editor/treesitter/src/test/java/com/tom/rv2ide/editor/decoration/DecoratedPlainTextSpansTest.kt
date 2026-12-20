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
package com.tom.rv2ide.editor.decoration

import io.github.rosemoe.sora.lang.styling.span.SpanExtAttrs
import io.github.rosemoe.sora.text.Content
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.DecorationSpan
import org.appdevforall.codeonthego.plugins.extensions.EditorDecorationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 纯文本 / Markdown 等无语法文件也能读取插件编辑器装饰。 */
class DecoratedPlainTextSpansTest {

  private fun provider(
      decorate: (CharSequence, Int, Int, Boolean) -> List<DecorationSpan>
  ): EditorDecorationProvider =
      object : EditorDecorationProvider {
        override fun initialize(context: PluginContext): Boolean = true

        override fun activate(): Boolean = true

        override fun deactivate(): Boolean = true

        override fun dispose() = Unit

        override fun decorate(
            text: CharSequence,
            start: Int,
            end: Int,
            isDark: Boolean,
        ): List<DecorationSpan> = decorate(text, start, end, isDark)
      }

  @After
  fun tearDown() {
    EditorDecorationRegistry.update(emptyList())
    EditorDecorationRegistry.isDark = false
  }

  @Test
  fun mergesProviderSpansIntoPlainTextLine() {
    val content = Content("# Heading\n\nbody\n")
    EditorDecorationRegistry.update(
        listOf(
            provider { text, start, end, _ ->
              val line = text.substring(start, end)
              if (line.startsWith("#")) {
                listOf(
                    DecorationSpan(start, start + 1, 0xFFB45309.toInt()),
                    DecorationSpan(start + 2, end, 0xFF005CC5.toInt()),
                )
              } else {
                emptyList()
              }
            }
        )
    )

    val spans = DecoratedPlainTextSpans(content)
    val reader = spans.read()
    reader.moveToLine(0)
    assertEquals(3, reader.getSpanCount())
    assertEquals(listOf(0, 1, 2), reader.getSpansOnLine(0).map { it.column })
    assertNotNull(reader.getSpanAt(0).getSpanExt(SpanExtAttrs.EXT_COLOR_RESOLVER))
    assertNotNull(reader.getSpanAt(2).getSpanExt(SpanExtAttrs.EXT_COLOR_RESOLVER))

    // 没有装饰的正文行仍有一个普通文本 span
    reader.moveToLine(2)
    assertEquals(1, reader.getSpanCount())
    assertEquals(0, reader.getSpanAt(0).column)
  }

  @Test
  fun providerFailureIsIsolatedAndNoProvidersStaysPlain() {
    val content = Content("# Heading\n")
    EditorDecorationRegistry.update(
        listOf(
            provider { _, _, _, _ -> throw IllegalStateException("boom") },
        )
    )
    val spans = DecoratedPlainTextSpans(content)
    val reader = spans.read()
    reader.moveToLine(0)
    assertEquals(1, reader.getSpanCount())
    assertEquals(0, reader.getSpanAt(0).column)

    EditorDecorationRegistry.update(emptyList())
    val plain = DecoratedPlainTextSpans(content).read()
    plain.moveToLine(0)
    assertEquals(1, plain.getSpanCount())
    assertEquals(1, plain.getSpansOnLine(0).size)
  }
}
