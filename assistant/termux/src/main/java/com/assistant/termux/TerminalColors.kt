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

package com.assistant.termux

import com.termux.terminal.TerminalColors
import java.util.Properties

/** 终端的配色。容器相关的逻辑在 `:proot` 模块，这里只管终端视图的外观。 */
object TerminalColors {

  /**
   * 把终端配色设成深色。
   *
   * <p><b>为什么必须显式设</b>：`TerminalColors.COLOR_SCHEME` 是进程级的静态单例，默认
   * 前景色接近白色。本 App 的窗口背景是浅色，于是出现白字白底，整屏几乎读不出内容。
   *
   * <p><b>必须在建会话之前调用</b>：`TerminalEmulator` 构造时把当时的配色方案拷进自己的
   * 实例，改晚了不生效。
   *
   * <p>用 Termux 自带的深色默认值，与 Termux 官方 App 一致，不自创配色。
   */
  fun applyDarkColorScheme() {
    val props = Properties()
    props["foreground"] = "#FFFFFF"
    props["background"] = "#000000"
    props["cursor"] = "#FFFFFF"
    // 标准 ANSI 16 色。
    val ansi =
        listOf(
            "#000000",
            "#CD0000",
            "#00CD00",
            "#CDCD00",
            "#0000EE",
            "#CD00CD",
            "#00CDCD",
            "#E5E5E5",
            "#7F7F7F",
            "#FF0000",
            "#00FF00",
            "#FFFF00",
            "#5C5CFF",
            "#FF00FF",
            "#00FFFF",
            "#FFFFFF",
        )
    ansi.forEachIndexed { index, color -> props["color$index"] = color }
    TerminalColors.COLOR_SCHEME.updateWith(props)
  }
}
