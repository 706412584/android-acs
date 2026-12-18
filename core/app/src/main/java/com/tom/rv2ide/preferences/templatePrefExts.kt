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
import com.tom.rv2ide.activities.TemplateManagerActivity
import com.tom.rv2ide.resources.R.drawable
import com.tom.rv2ide.resources.R.string
import kotlinx.parcelize.Parcelize

/** 设置页的「模板管理」入口（06 阶段 1）。 */
@Parcelize
class TemplateManagerEntryPreference(
    override val key: String = "idepref_template_manager",
    override val title: Int = string.template_manager_title,
    override val summary: Int? = string.template_manager_summary,
    override val icon: Int? = drawable.ic_add_module,
) : SimplePreference() {

  override fun onCreatePreference(context: Context): Preference = Preference(context)

  override fun onPreferenceClick(preference: Preference): Boolean {
    preference.context.startActivity(
        Intent(preference.context, TemplateManagerActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        })
    return true
  }
}
