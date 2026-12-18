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

/**
 * 首批 IDE 控件 tooltip tag（04 Phase 3）。
 *
 * <p>每个常量必须在 `tools/docdb/content/tooltips/tooltips.yaml`（category `ide`）里有一行；
 * 设备端 `TooltipQueryDeviceTest` 会逐条校验，防止「接入了 tag 却没有内容」。
 */
object TooltipTag {
  const val MAIN_BUILD = "main_build"
  const val MAIN_SYNC = "main_sync"
  const val EDITOR_TERMINAL = "editor_terminal"
  const val AI_AGENT_INPUT = "ai_agent_input"
  const val HELP_HOME = "help_home"

  /** 供覆盖率测试遍历。 */
  @JvmField
  val ALL: List<String> =
      listOf(MAIN_BUILD, MAIN_SYNC, EDITOR_TERMINAL, AI_AGENT_INPUT, HELP_HOME)
}
