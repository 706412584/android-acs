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
package com.tom.rv2ide.eventbus.events.plugin

import com.tom.rv2ide.eventbus.events.Event

/** 插件崩溃事件（供 UI 提示与崩溃日志）。 */
data class PluginCrashedEvent(
    val pluginId: String,
    val pluginName: String,
    val crashCount: Int,
    val wasDisabled: Boolean,
    val stackTrace: String,
) : Event()
