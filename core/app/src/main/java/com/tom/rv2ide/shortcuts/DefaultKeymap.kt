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

/** 内置键位，作为最低的 [KeymapLayer]。 */
object DefaultKeymap {

  /** [layer] 返回的层名。 */
  const val LAYER_NAME = "defaults"

  /** 返回所有 [ShortcutGroupProvider] 分组贡献的内置绑定。 */
  fun layer(): KeymapLayer =
      KeymapLayer(
          LAYER_NAME,
          ShortcutGroupProvider().all().flatMap { it.shortcuts() }.map { KeymapEntry.Add(it) },
      )
}
