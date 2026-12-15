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

package com.tom.rv2ide.utils

import android.content.Context

/**
 * Linux 容器运行时的开关选项（保存在 `ai_agent_tools` 偏好里）。
 *
 * <p>目前只有一项：是否关闭 proot 的 seccomp 加速（某些设备/内核上开启会导致启动失败）。
 */
object UbuntuRuntimeOptions {

  const val PREFS_NAME = "ai_agent_tools"
  const val PREF_KEY_NO_SECCOMP = "ubuntu_no_seccomp"

  private fun prefs(context: Context) =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** 是否给 proot 关闭 seccomp。默认 false（保持现有行为）。 */
  @JvmStatic
  fun noSeccomp(context: Context): Boolean = prefs(context).getBoolean(PREF_KEY_NO_SECCOMP, false)

  @JvmStatic
  fun setNoSeccomp(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(PREF_KEY_NO_SECCOMP, enabled).apply()
    com.tom.rv2ide.proot.ProotRuntimeSettings.noSeccomp = enabled
  }

  /** 把持久化偏好同步到 proot 模块的全局开关（App 启动时调用）。 */
  @JvmStatic
  fun syncToProot(context: Context) {
    com.tom.rv2ide.proot.ProotRuntimeSettings.noSeccomp = noSeccomp(context)
  }
}
