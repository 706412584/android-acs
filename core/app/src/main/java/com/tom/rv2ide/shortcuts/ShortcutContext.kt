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

/**
 * 键位绑定生效的上下文。
 *
 * <p>优先级：`MODAL` > `EDITOR` > `MAIN` > `APP_GLOBAL`。
 */
enum class ShortcutContext {
  /** 所有界面。 */
  APP_GLOBAL,
  /** 主屏（MainActivity）。 */
  MAIN,
  /** 编辑器屏（EditorHandlerActivity）。 */
  EDITOR,
  /** 有对话框覆盖界面时只激活全局与模态上下文。 */
  MODAL,
}
