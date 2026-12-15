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

package com.tom.rv2ide.proot

/**
 * 全局 proot 运行时兼容开关（由 App 层根据用户偏好在启动时同步）。
 *
 * <p>模块本身不依赖 Android 偏好；终端等直接构造 [LinuxContainer] 的调用方也能
 * 通过这里拿到 PROOT_NO_SECCOMP 设置。
 */
object ProotRuntimeSettings {
  @Volatile
  @JvmStatic
  var noSeccomp: Boolean = false

  /** 当前激活的 rootfs 目录名（由 App 层在启动/切换时同步）。 */
  @Volatile
  @JvmStatic
  var activeRootfsName: String? = null
}
