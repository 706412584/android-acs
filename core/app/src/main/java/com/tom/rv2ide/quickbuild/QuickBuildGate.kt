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

package com.tom.rv2ide.quickbuild

import com.tom.rv2ide.BuildConfig
import com.tom.rv2ide.preferences.internal.DevOpsPreferences
import java.io.File

/**
 * 02 Quick Build 的实验门控：**默认关闭**。
 *
 * <p>两级来源（对应设计 §4.13）：
 * 1. [DevOpsPreferences.quickBuildEnabled] —— 开发者选项里的持久开关；
 * 2. 仅 debug 构建：`/sdcard/Download/AndroidCodeStudio.quickbuild` 文件存在即视为开启，
 *    便于实机自动化/验证（release 不读文件）。
 *
 * <p>门控点集中在入口（按钮可见性、[QuickBuildGraphWarmUp] 预热、prebuild 触发），核心逻辑
 * 内部不散落开关。关闭时不得影响现有 Run/构建/安装路径，也不得解压 Quick Build 资产。
 */
object QuickBuildGate {

  /** 仅 debug 构建读取的文件旗标。 */
  val debugFlagFile: File
    get() = File("/sdcard/Download/AndroidCodeStudio.quickbuild")

  /** 每次调用都重新读取，方便验证时用 adb 切换开关后无需重启（flag 文件）或重进编辑器（偏好）。 */
  fun isEnabled(): Boolean {
    if (BuildConfig.DEBUG && debugFlagFile.isFile) {
      return true
    }
    val pref = runCatching { DevOpsPreferences.quickBuildEnabled }.getOrDefault(false)
    if (BuildConfig.DEBUG) {
      android.util.Log.i(
          "QB-Gate",
          "isEnabled=$pref debug=${BuildConfig.DEBUG} flagFile=${debugFlagFile.absolutePath} exists=${debugFlagFile.exists()}",
      )
    }
    return pref
  }

  fun setEnabled(enabled: Boolean) {
    DevOpsPreferences.quickBuildEnabled = enabled
  }
}
