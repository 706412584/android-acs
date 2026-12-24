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

package com.tom.rv2ide.documentation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.tom.rv2ide.activities.HelpActivity
import com.tom.rv2ide.idetooltips.ToolTipManager
import com.tom.rv2ide.idetooltips.TooltipHost

/**
 * 把 app 的帮助页/外链能力注入 `:core:idetooltips`（04 Phase 3）。
 *
 * <p>模块依赖方向是 app → 库，所以 tooltip 模块只定义 [TooltipHost] 回调，由这里在启动时
 * 注册真实实现。
 */
object TooltipHostBootstrap {
  @JvmStatic
  fun install() {
    ToolTipManager.host =
      object : TooltipHost {
        override fun openHelp(
          context: Context,
          url: String,
          title: String,
        ) {
          HelpActivity.launch(context, url, title)
        }

        override fun openExternal(
          activity: Activity,
          url: String,
        ) {
          if (!OffDeviceRequests.openWithConsent(activity, url)) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
          }
        }
      }
  }
}
