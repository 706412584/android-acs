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
 * 一条 IDE tooltip（04 Phase 3 Tier 1/2/3）。
 *
 * <p>Ported from CodeOnTheGo `idetooltips/IDETooltipItem.kt` (GPL-3.0).
 *
 * @property rowId 行标识（v3 与 [id] 同为 tooltipId）
 * @property id `TooltipTexts.id` / `Tooltips.id`
 * @property category `TooltipCategories.category`（如 `ide` / `java` / `kotlin` / `xml`）
 * @property tag 控件上的 tag（见 [TooltipTag]）
 * @property summary Tier 1 摘要（可含 HTML）
 * @property detail Tier 2 详情（可含 HTML，可为空）
 * @property buttons 按钮 `(描述, 绝对 URL)`，按 `buttonNumberId` 排序；相对 uri 已补
 *   `http://localhost:6174/` 前缀
 * @property lastChange 数据库版本戳（`DatabaseVersionResolver.resolveDatabaseVersion`）
 */
data class IDETooltipItem(
    val rowId: Int,
    val id: Int,
    val category: String,
    val tag: String,
    val summary: String,
    val detail: String,
    val buttons: ArrayList<Pair<String, String>>,
    val lastChange: String,
)
