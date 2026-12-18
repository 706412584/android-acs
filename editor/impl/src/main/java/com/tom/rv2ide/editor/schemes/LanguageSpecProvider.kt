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

package com.tom.rv2ide.editor.schemes

import android.content.Context
import com.tom.rv2ide.editor.language.treesitter.TreeSitterLanguageSpec
import com.tom.rv2ide.editor.language.treesitter.predicates.AnyOfPredicate
import com.tom.rv2ide.editor.language.treesitter.predicates.EqualPredicate
import com.tom.rv2ide.editor.language.treesitter.predicates.MatchPredicate
import com.tom.rv2ide.editor.language.treesitter.predicates.NotEqualPredicate
import com.tom.rv2ide.editor.language.treesitter.predicates.NotMatchPredicate
import com.tom.rv2ide.treesitter.TSLanguage
import io.github.rosemoe.sora.editor.ts.LocalsCaptureSpec
import io.github.rosemoe.sora.editor.ts.TsLanguageSpec
import java.io.FileNotFoundException
import org.slf4j.LoggerFactory

/**
 * Provides language spec instances for tree sitter languages.
 *
 * @author Akash Yadav
 */
object LanguageSpecProvider {

  private const val BASE_SPEC_PATH = "editor/treesitter"
  private val log = LoggerFactory.getLogger(LanguageSpecProvider::class.java)

  @JvmStatic
  @JvmOverloads
  fun getLanguageSpec(
      context: Context,
      type: String,
      lang: TSLanguage,
      localsCaptureSpec: LocalsCaptureSpec = LocalsCaptureSpec.DEFAULT,
  ): TreeSitterLanguageSpec {
    val editorLangSpec =
        TsLanguageSpec(
            language = lang,
            highlightScmSource = readScheme(context, type, "highlights"),
            localsScmSource = readScheme(context, type, "locals"),
            codeBlocksScmSource = readScheme(context, type, "blocks"),
            bracketsScmSource = readScheme(context, type, "brackets"),
            localsCaptureSpec = localsCaptureSpec,
            predicates =
                listOf(
                    MatchPredicate,
                    NotMatchPredicate,
                    EqualPredicate,
                    NotEqualPredicate,
                    AnyOfPredicate,
                ),
        )
    return TreeSitterLanguageSpec(
        spec = editorLangSpec,
        indentsQueryScm = readScheme(context, type, "indents"),
    )
  }

  private fun readScheme(context: Context, type: String, name: String): String {
    return try {
      context.assets.open("${BASE_SPEC_PATH}/${type}/${name}.scm").reader().readText()
    } catch (e: Exception) {
      if (e !is FileNotFoundException) {
        // log everything except FileNotFoundException
        log.error("Failed to read scheme file {} for type {}", name, type, e)
      }
      ""
    }
  }

  /**
   * 插件语法（01 P1）：从插件 APK 的 [assets] 的 [queriesDir] 目录读取 `<name>.scm` 查询文件。
   */
  @JvmStatic
  @JvmOverloads
  fun getLanguageSpec(
      assets: android.content.res.AssetManager,
      queriesDir: String,
      type: String,
      lang: TSLanguage,
      localsCaptureSpec: LocalsCaptureSpec = LocalsCaptureSpec.DEFAULT,
  ): TreeSitterLanguageSpec {
    val base = queriesDir.trim('/').let { if (it.isEmpty()) "" else "$it/" }
    val editorLangSpec =
        TsLanguageSpec(
            language = lang,
            highlightScmSource = readPluginScheme(assets, base, type, "highlights"),
            localsScmSource = readPluginScheme(assets, base, type, "locals"),
            codeBlocksScmSource = readPluginScheme(assets, base, type, "blocks"),
            bracketsScmSource = readPluginScheme(assets, base, type, "brackets"),
            localsCaptureSpec = localsCaptureSpec,
            predicates =
                listOf(
                    MatchPredicate,
                    NotMatchPredicate,
                    EqualPredicate,
                    NotEqualPredicate,
                    AnyOfPredicate,
                ),
        )
    return TreeSitterLanguageSpec(
        spec = editorLangSpec,
        indentsQueryScm = readPluginScheme(assets, base, type, "indents"),
    )
  }

  private fun readPluginScheme(
      assets: android.content.res.AssetManager,
      base: String,
      type: String,
      name: String,
  ): String {
    return try {
      assets.open("$base$name.scm").reader().readText()
    } catch (e: Exception) {
      if (e !is FileNotFoundException) {
        log.error("Failed to read plugin scheme file {} for type {}", name, type, e)
      }
      ""
    }
  }
}
