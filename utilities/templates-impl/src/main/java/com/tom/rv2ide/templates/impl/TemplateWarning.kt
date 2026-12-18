/*
 *  This file is part of AndroidIDE.
 *
 *  Ported from CodeOnTheGo `templates-impl/.../impl/TemplateWarning.kt`
 *  (GPL-3.0, original copyright the AndroidIDE/CodeOnTheGo authors).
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
 *  along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.impl

/**
 * A non-fatal problem encountered while loading or executing a template.
 *
 * @property resId String resource describing the problem.
 * @property args Format arguments for [resId].
 */
data class TemplateWarning(
    val resId: Int,
    val args: List<Any?>,
)
