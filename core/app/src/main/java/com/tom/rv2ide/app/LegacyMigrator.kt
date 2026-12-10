/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.util.Xml
import java.io.File
import org.xmlpull.v1.XmlPullParser

/**
 * 旧版（`com.tom.rv2ide`，显示名 Android Code Studio）用户数据一次性迁移。
 *
 * <p><b>迁移范围</b>（用户确认，2026-12-10）：
 * <ul>
 *   <li>AI 助手数据：`ai/` 目录（会话 JSONL、providers.json、长期记忆、skills、
 *       attachments、diffs）。会话里引用的工程路径两包通用
 *       （`/storage/emulated/0/AndroidIDEProjects` 共用），迁移后可直接继续聊。</li>
 *   <li>设置偏好：AI 工具开关/权限/提示词模板/用量统计、主偏好（主题/编辑器/
 *       AI 配置）、git 凭据、SSH 配置、云构建凭据、atc 向导选择。</li>
 * </ul>
 *
 * <p><b>不迁移</b>：Termux rootfs（旧前缀二进制装进新包必失败，重走向导）、
 * Android SDK、终端会话状态、构建状态缓存、系统生成的偏好。
 *
 * <p><b>通道</b>：Android 10+ 不允许读他包 `Android/data`，且两包 UID 不同，
 * 直接读旧版私有目录不可行。约定走**共享存储导出包**：
 * `/storage/emulated/0/AndroidIDE-legacy-export/`（`ai/` + `prefs/`）。
 * 旧版侧需要等价的「导出数据」入口（属旧包行为，不在本仓库实现）；
 * 用户也可手动 `run-as` 归档。检测不到导出包时静默等待下次启动再试。
 *
 * <p><b>幂等</b>：成功后在自身偏好落标记，绝不重复执行。
 * 调用点：[IDEApplication.onCreate] 后台线程；异常只记日志不阻塞启动。
 */
object LegacyMigrator {

  private const val TAG = "LegacyMigrator"
  private const val PREF_DONE = "done"
  private const val LEGACY_PACKAGE = "com.tom.rv2ide"
  private const val EXPORT_DIR = "AndroidIDE-legacy-export"

  /** 迁移的偏好文件（无包名前缀，两版同名）。 */
  private val PREFS_TO_MIGRATE =
      listOf(
          "ai_agent_tools",
          "ai_permissions",
          "ai_prompt_templates",
          "ai_usage_stats",
          "ai_preferences",
          "file_browser_prefs",
          "git_credentials",
          "ssh_profiles",
          "cloud_build_credentials",
          "atc_wizard_prefs",
      )

  /** 是否已完成（含「旧版未安装」的终态）。 */
  @JvmStatic fun isDone(context: Context): Boolean =
      marker(context).getBoolean(PREF_DONE, false)

  /** 入口（后台线程）。 */
  @JvmStatic fun migrateIfNeeded(context: Context) {
    if (isDone(context)) return
    try {
      val export = findExport(context)
      if (export == null) {
        if (!isLegacyInstalled(context)) {
          marker(context).edit().putBoolean(PREF_DONE, true).apply()
          Log.d(TAG, "legacy not installed; marked done")
        } else {
          Log.i(TAG, "legacy installed but no export dir; retry next launch")
        }
        return
      }
      val aiCount = migrateAi(context, File(export, "ai"))
      val prefCount = migratePrefs(context, File(export, "prefs"))
      marker(context).edit().putBoolean(PREF_DONE, true).apply()
      Log.i(TAG, "migration done: $aiCount ai files, $prefCount pref files")
    } catch (e: Exception) {
      Log.e(TAG, "migration failed; retry next launch", e)
    }
  }

  private fun marker(context: Context): SharedPreferences =
      context.getSharedPreferences("legacy_migration", Context.MODE_PRIVATE)

  private fun isLegacyInstalled(context: Context): Boolean =
      try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(LEGACY_PACKAGE, 0) != null
      } catch (_: Exception) {
        false
      }

  /** 共享存储根：`/storage/emulated/0/`。 */
  private fun sharedRoot(context: Context): File? =
      context.getExternalFilesDir(null)?.parentFile?.parentFile?.parentFile?.parentFile

  private fun findExport(context: Context): File? {
    val root = sharedRoot(context) ?: return null
    val dir = File(root, EXPORT_DIR)
    return if (File(dir, "ai").isDirectory || File(dir, "prefs").isDirectory) dir else null
  }

  /** 并入 `ai/` 目录；已存在的文件不覆盖（防误迁覆盖新数据）。返回拷贝文件数。 */
  private fun migrateAi(context: Context, srcAi: File): Int {
    if (!srcAi.isDirectory) return 0
    val dstAi = File(context.filesDir, "ai")
    return copyTree(srcAi, dstAi)
  }

  /**
   * 偏好迁移：解析导出的 SharedPreferences XML（`<map>` 根，子节点 int/long/
   * float/boolean/string/set），写入当前同名偏好。旧版主偏好文件名带旧包名，
   * 导出时统一归一为 `main_preferences.xml`，落盘时映射到当前包名。
   */
  private fun migratePrefs(context: Context, srcPrefs: File): Int {
    if (!srcPrefs.isDirectory) return 0
    var count = 0
    for (name in PREFS_TO_MIGRATE) {
      val f = File(srcPrefs, "$name.xml")
      if (f.isFile && applyPrefXml(context, name, f)) count++
    }
    val main = File(srcPrefs, "main_preferences.xml")
    if (main.isFile && applyPrefXml(context, context.packageName + "_preferences", main)) count++
    return count
  }

  /** 解析并应用一个偏好 XML。返回是否有写入。 */
  private fun applyPrefXml(context: Context, targetName: String, xmlFile: File): Boolean {
    return try {
      val sp = context.getSharedPreferences(targetName, Context.MODE_PRIVATE)
      val editor = sp.edit()
      var wrote = false
      val parser = Xml.newPullParser()
      parser.setInput(xmlFile.reader())
      var event = parser.eventType
      var inMap = false
      while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
          XmlPullParser.START_TAG -> {
            val tag = parser.name
            if (tag == "map") {
              inMap = true
            } else if (inMap) {
              val key = parser.getAttributeValue(null, "name")
              if (key != null) {
                when (tag) {
                  "int" ->
                      parser.getAttributeValue(null, "value")?.toIntOrNull()?.let {
                        editor.putInt(key, it)
                        wrote = true
                      }
                  "long" ->
                      parser.getAttributeValue(null, "value")?.toLongOrNull()?.let {
                        editor.putLong(key, it)
                        wrote = true
                      }
                  "float" ->
                      parser.getAttributeValue(null, "value")?.toFloatOrNull()?.let {
                        editor.putFloat(key, it)
                        wrote = true
                      }
                  "boolean" -> {
                    parser.getAttributeValue(null, "value")?.let {
                      editor.putBoolean(key, it == "true")
                      wrote = true
                    }
                  }
                  "string" -> {
                    editor.putString(key, parser.nextText())
                    wrote = true
                  }
                  "set" -> {
                    // 导出端已把 StringSet 展平成 JSON 数组字符串；此处按 string 落盘，
                    // 需要时由读取侧兼容。直接解析 <set> 的 <string> 子项也一并支持。
                    val items = mutableSetOf<String>()
                    while (true) {
                      val next = parser.next()
                      if (next == XmlPullParser.END_TAG && parser.name == "set") break
                      if (next == XmlPullParser.START_TAG && parser.name == "string") {
                        items.add(parser.nextText())
                      }
                      if (next == XmlPullParser.END_DOCUMENT) break
                    }
                    if (items.isNotEmpty()) {
                      editor.putStringSet(key, items)
                      wrote = true
                    }
                  }
                }
              }
            }
          }
          XmlPullParser.END_TAG -> if (parser.name == "map") inMap = false
        }
        event = parser.next()
      }
      if (wrote) editor.apply()
      wrote
    } catch (e: Exception) {
      Log.w(TAG, "pref apply failed: $targetName (${e.message})")
      false
    }
  }

  /** 递归拷贝（不覆盖已存在）。返回拷贝的文件数。 */
  private fun copyTree(src: File, dst: File): Int {
    if (src.isFile) {
      if (dst.exists()) return 0
      dst.parentFile?.mkdirs()
      dst.writeBytes(src.readBytes())
      return 1
    }
    if (!src.isDirectory) return 0
    dst.mkdirs()
    var n = 0
    src.listFiles()?.forEach { child ->
      n += copyTree(child, File(dst, child.name))
    }
    return n
  }
}
