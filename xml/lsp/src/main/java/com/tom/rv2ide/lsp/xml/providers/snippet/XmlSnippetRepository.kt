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

package com.tom.rv2ide.lsp.xml.providers.snippet

import com.tom.rv2ide.lsp.snippets.ISnippet
import com.tom.rv2ide.lsp.snippets.SnippetParser
import com.tom.rv2ide.lsp.snippets.SnippetRegistry

/**
 * Repository for XML snippets.
 *
 * @author Akash Yadav
 */
object XmlSnippetRepository {

  @Volatile private var builtIn: Map<IXmlSnippetScope, List<ISnippet>> = emptyMap()

  /** 内置片段 + 插件贡献（01 P1，`SnippetRegistry` 按 `scope.filename` 合并）。 */
  val snippets: Map<IXmlSnippetScope, List<ISnippet>>
    get() {
      val result = LinkedHashMap<IXmlSnippetScope, List<ISnippet>>()
      for (scope in XML_SNIPPET_SCOPES) {
        val base = builtIn[scope].orEmpty()
        val plugin = SnippetRegistry.pluginSnippets("xml", scope.filename)
        if (base.isNotEmpty() || plugin.isNotEmpty()) {
          result[scope] = if (plugin.isEmpty()) base else base + plugin
        }
      }
      return result
    }

  fun init() {
    builtIn = SnippetParser.parse("xml", XML_SNIPPET_SCOPES)
  }
}
