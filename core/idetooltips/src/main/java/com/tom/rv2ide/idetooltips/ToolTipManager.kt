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

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.tom.rv2ide.documentation.DocDbDebugFlags
import com.tom.rv2ide.utils.Environment
import java.io.File
import org.slf4j.LoggerFactory

/**
 * Tooltip 数据读取入口（04 Phase 3，非 UI 部分）。
 *
 * <p>Ported from CodeOnTheGo `idetooltips/ToolTipManager.kt` (GPL-3.0) 的数据层；弹窗 UI 与长按
 * 接入属 UI 工作。修正了 CoGo 在对象静态初始化时读 `Environment.DOC_DB` 的问题：这里每次调用
 * 时才解析数据库路径。
 *
 * <p>阻塞 I/O：调用方在 IO 线程调用。每次查询打开/关闭只读库（同 CoGo）。
 */
object ToolTipManager {

  private val log = LoggerFactory.getLogger(ToolTipManager::class.java)

  /**
   * 查询一条 tooltip；不存在/读失败返回 null（不抛）。
   *
   * @param context 未使用，保留与 CoGo 签名兼容
   */
  @JvmStatic
  @Suppress("UNUSED_PARAMETER")
  fun getTooltip(
      context: Context?,
      category: String,
      tag: String,
  ): IDETooltipItem? = getTooltip(resolveActiveDatabase(), category, tag)

  /** 从指定数据库文件查询 tooltip；不存在/读失败返回 null。 */
  @JvmStatic
  fun getTooltip(
      databaseFile: File?,
      category: String,
      tag: String,
  ): IDETooltipItem? {
    val file = databaseFile?.takeIf { it.isFile } ?: return null
    return try {
      SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use {
          database ->
        try {
          TooltipQuery.queryTooltip(database, category, tag)
        } catch (e: NoTooltipFoundException) {
          log.debug("No tooltip for category '{}' tag '{}'", category, tag)
          null
        } catch (e: Exception) {
          log.warn("Failed to read tooltip for category '{}' tag '{}'", category, tag, e)
          null
        }
      }
    } catch (e: Exception) {
      log.warn("Failed to open documentation database '{}'", file.absolutePath, e)
      null
    }
  }

  /**
   * 当前生效的数据库文件：debug 构建下 `/sdcard/Download/documentation.db` 比安装库新
   * （mtime 更大或大小不同）时用调试库，否则用安装库 [Environment.DOC_DB]。
   */
  @JvmStatic
  fun resolveActiveDatabase(): File? {
    val installed = Environment.DOC_DB
    val debug = DocDbDebugFlags.debugDatabaseFile()
    if (debug != null && debug.isFile) {
      val installedTimestamp = if (installed != null && installed.isFile) installed.lastModified() else -1L
      val installedSize = if (installed != null && installed.isFile) installed.length() else -1L
      if (debug.lastModified() > installedTimestamp || debug.length() != installedSize) {
        return debug
      }
    }
    return installed?.takeIf { it.isFile }
  }
}
