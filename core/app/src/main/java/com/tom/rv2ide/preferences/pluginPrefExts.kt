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
package com.tom.rv2ide.preferences

import android.content.Context
import android.content.Intent
import androidx.preference.Preference
import com.tom.rv2ide.activities.PluginManagerActivity
import com.tom.rv2ide.resources.R.drawable
import com.tom.rv2ide.resources.R.string
import kotlinx.parcelize.Parcelize

/**
 * 设置页的「插件管理」入口（01 P0）。
 *
 * <p>用无 lambda 的 Parcelize 子类：Parcelize 重建时会丢弃 lambda 回调，重写
 * `onPreferenceClick` 才能在配置变更后仍可点击。
 */
@Parcelize
class PluginManagerEntryPreference(
    override val key: String = "idepref_plugin_manager",
    override val title: Int = string.plugin_manager_title,
    override val summary: Int? = string.plugin_manager_summary,
    override val icon: Int? = drawable.ic_extensions,
) : SimplePreference() {

  override fun onCreatePreference(context: Context): Preference = Preference(context)

  override fun onPreferenceClick(preference: Preference): Boolean {
    preference.context.startActivity(
        Intent(preference.context, PluginManagerActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        })
    return true
  }
}
