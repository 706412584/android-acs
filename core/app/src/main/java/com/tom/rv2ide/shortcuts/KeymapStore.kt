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

import java.io.File
import java.io.IOException

/**
 * 一次重载用户 keymap 文件的结果。
 *
 * @property problems 文件中被拒绝的内容；加载干净或文件不存在时为空。
 */
data class KeymapLoadReport(
    val problems: List<KeymapProblem>,
)

/**
 * 持有当前生效的 keymap：内置默认层，加上用户 keymap 文件（若存在）。
 *
 * <p>移植自 CoGo 的 `shortcuts/KeymapStore.kt`；新增可选的 [pluginLayers] 为插件层预留
 * 插入点（defaults < plugin layers < user）。
 *
 * @param userFileProvider 提供用户 keymap 文件；IDE home 目录未知时返回 null。文件本身可以
 *   尚不存在。
 * @param defaults 内置键位，最低层。
 * @param parser 把用户文件内容解析为最高层。
 * @param pluginLayers 插件贡献的层（当前为空；Phase 4 接入）。
 */
class KeymapStore(
    private val userFileProvider: () -> File?,
    private val defaults: KeymapLayer,
    private val parser: KeymapFileParser,
    private val pluginLayers: () -> List<KeymapLayer> = { emptyList() },
) {

  /** 用于分发的 keymap；在首次 [reloadIfChanged] 之前仅包含默认层。 */
  @Volatile
  var keymap: Keymap = Keymap.compose(listOf(defaults))
    private set

  /** 最近一次 [reloadIfChanged] 产生的报告；尚未加载时为 null。 */
  @Volatile
  var lastReport: KeymapLoadReport? = null
    private set

  /** 用户 keymap 文件；IDE home 目录未知时为 null。 */
  fun userFile(): File? = userFileProvider()

  // 首次加载前为 null；读取失败后也重置为 null，以便下次重载重试。
  private var loaded: UserKeymapContent? = null

  /**
   * 重新读取 [userFile]，内容与上次加载不同时重建 keymap；首次调用总会加载。
   *
   * <p>按内容而非修改时间判断变化：一次编辑可能同时保持修改时间与文件长度不变。会在调用线程
   * 做磁盘 I/O，请放在非主线程调用。
   *
   * @return 本次重载的报告；内容未变或文件位置未知时返回 null。
   */
  @Synchronized
  fun reloadIfChanged(): KeymapLoadReport? {
    val userFile = userFileProvider() ?: return null
    val current =
        try {
          if (userFile.exists()) {
            UserKeymapContent.Present(userFile.readText())
          } else {
            UserKeymapContent.Absent
          }
        } catch (e: IOException) {
          loaded = null
          keymap = Keymap.compose(layersWithoutUser())
          val report =
              KeymapLoadReport(
                  listOf(KeymapProblem(null, "cannot read ${userFile.name}: ${e.message}")),
              )
          lastReport = report
          return report
        }
    if (current == loaded) return null
    loaded = current

    val report =
        when (current) {
          UserKeymapContent.Absent -> {
            keymap = Keymap.compose(layersWithoutUser())
            KeymapLoadReport(emptyList())
          }

          is UserKeymapContent.Present -> {
            val result = parser.parse(current.text, "user")
            keymap = Keymap.compose(layersWithoutUser() + result.layer)
            KeymapLoadReport(result.problems)
          }
        }
    lastReport = report
    return report
  }

  private fun layersWithoutUser(): List<KeymapLayer> = listOf(defaults) + pluginLayers()

  /**
   * 插件层变化后重建 keymap（03 Phase 4）：保留已加载的用户层内容，只重新读取
   * [pluginLayers]。用户文件尚未加载时仅用默认层 + 插件层。
   */
  @Synchronized
  fun reloadPluginLayers() {
    keymap =
        when (val content = loaded) {
          null -> Keymap.compose(layersWithoutUser())
          UserKeymapContent.Absent -> Keymap.compose(layersWithoutUser())
          is UserKeymapContent.Present ->
              Keymap.compose(layersWithoutUser() + parser.parse(content.text, "user").layer)
        }
  }
}

/** 读取时用户 keymap 文件的内容。 */
private sealed interface UserKeymapContent {

  /** 文件不存在。 */
  data object Absent : UserKeymapContent

  /** 文件存在，内容为 [text]。 */
  data class Present(val text: String) : UserKeymapContent
}
