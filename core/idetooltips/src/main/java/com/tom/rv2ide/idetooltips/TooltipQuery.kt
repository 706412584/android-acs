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

package com.tom.rv2ide.idetooltips

import android.database.sqlite.SQLiteDatabase
import com.tom.rv2ide.documentation.DocumentationRequestInterceptor
import com.tom.rv2ide.documentation.utils.DatabaseVersionResolver

/** 给定 `(category, tag)` 在库里没有 tooltip。 */
class NoTooltipFoundException(message: String) : Exception(message)

/** 同一 `(category, tag)` 在库里有多行（数据库损坏）。 */
class DatabaseCorruptionException(message: String) : Exception(message)

/**
 * 读取 `documentation.db` 的 Tier 1/2 tooltip 与 Tier 3 按钮（04 Phase 3）。
 *
 * <p>Ported from CodeOnTheGo `idetooltips/TooltipQuery.kt` (GPL-3.0)。
 */
object TooltipQuery {

  private const val QUERY_TOOLTIP =
      """
      SELECT T.id, X.summary, X.detail
      FROM   Tooltips T
      JOIN   TooltipTexts X ON X.id = T.id
      WHERE  T.categoryId IN (SELECT id FROM TooltipCategories WHERE category = ?)
      AND    T.tag = ?
      """

  private const val QUERY_TOOLTIP_BUTTONS =
      """
      SELECT D.description, U.uri
      FROM   TooltipButtons B
      JOIN   TooltipButtonDescriptions D ON D.id = B.descriptionId
      JOIN   TooltipButtonUris U ON U.id = B.uriId
      WHERE  B.tooltipId = ?
      ORDER BY B.buttonNumberId
      """

  /**
   * 查询 `(category, tag)` 的 tooltip；先校验数据库声明 v3 keyed tooltip 形态。
   *
   * @throws IllegalStateException 数据库版本 < 3 或未声明版本
   * @throws NoTooltipFoundException 没有对应行
   * @throws DatabaseCorruptionException 同一键匹配到多行
   */
  @JvmStatic
  fun queryTooltip(
      database: SQLiteDatabase,
      category: String,
      tag: String,
  ): IDETooltipItem {
    DatabaseVersionResolver.requireKeyedTooltips(database)
    return readTooltip(database, category, tag)
  }

  /** 读取 tooltip（不做版本门禁，[queryTooltip] 已做）。 */
  @JvmStatic
  fun readTooltip(
      database: SQLiteDatabase,
      category: String,
      tag: String,
  ): IDETooltipItem {
    val rows = ArrayList<Triple<Int, String, String>>()
    database.rawQuery(QUERY_TOOLTIP, arrayOf(category, tag)).use { cursor ->
      while (cursor.moveToNext()) {
        rows += Triple(cursor.getInt(0), cursor.getString(1) ?: "", cursor.getString(2) ?: "")
      }
    }
    if (rows.isEmpty()) {
      throw NoTooltipFoundException("No tooltip found for category '$category' and tag '$tag'")
    }
    if (rows.size > 1) {
      throw DatabaseCorruptionException(
          "Expected one tooltip for category '$category' and tag '$tag', found ${rows.size}")
    }
    val (tooltipId, summary, detail) = rows[0]
    return IDETooltipItem(
        rowId = tooltipId,
        id = tooltipId,
        category = category,
        tag = tag,
        summary = summary,
        detail = detail,
        buttons = queryTooltipButtons(database, tooltipId),
        lastChange = DatabaseVersionResolver.resolveDatabaseVersion(database),
    )
  }

  /**
   * 按钮按 `buttonNumberId` 排序；相对 uri 补 `http://localhost:6174/` 前缀（含 `://` 的原样保留）。
   */
  @JvmStatic
  fun queryTooltipButtons(
      database: SQLiteDatabase,
      tooltipId: Int,
  ): ArrayList<Pair<String, String>> {
    val buttons = ArrayList<Pair<String, String>>()
    database.rawQuery(QUERY_TOOLTIP_BUTTONS, arrayOf(tooltipId.toString())).use { cursor ->
      while (cursor.moveToNext()) {
        val description = cursor.getString(0) ?: ""
        val rawUri = cursor.getString(1) ?: ""
        buttons += description to absoluteButtonUri(rawUri)
      }
    }
    return buttons
  }

  /** 相对 uri（如 `i/build-run.html`）拼到本地文档服务器 URL 空间。 */
  @JvmStatic
  fun absoluteButtonUri(rawUri: String): String {
    if (rawUri.contains("://")) return rawUri
    return "http://localhost:${DocumentationRequestInterceptor.PORT}/${rawUri.trimStart('/')}"
  }
}
