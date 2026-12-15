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
import java.io.IOException

/**
 * Ubuntu 容器的网络访问策略（保存在 `ai_agent_tools` 偏好 `ubuntu_network_policy`）。
 *
 * <p>默认允许。设为 `block` 后，所有会发起网络请求的 Ubuntu 操作（安装 rootfs、拉取
 * OCI 镜像、在容器内 apt 安装等）都必须在访问网络前调用 [requireNetwork]。
 */
object UbuntuNetworkPolicy {

  private const val PREFS_NAME = "ai_agent_tools"
  const val PREF_KEY = "ubuntu_network_policy"
  const val MODE_ALLOW = "allow"
  const val MODE_BLOCK = "block"

  private fun prefs(context: Context) =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  /** 纯函数：非法/空值一律视为允许。 */
  @JvmStatic
  fun normalizeMode(raw: String?): String = if (raw == MODE_BLOCK) MODE_BLOCK else MODE_ALLOW

  @JvmStatic fun mode(context: Context): String = normalizeMode(prefs(context).getString(PREF_KEY, MODE_ALLOW))

  @JvmStatic
  fun setMode(context: Context, mode: String) {
    prefs(context).edit().putString(PREF_KEY, normalizeMode(mode)).apply()
  }

  @JvmStatic fun isNetworkAllowed(context: Context): Boolean = mode(context) != MODE_BLOCK

  /**
   * 网络被禁止时抛出 [IOException]，消息固定为 `Ubuntu 网络策略已禁止网络操作：$operation`。
   *
   * <p>注意：Kotlin 调用方需捕获 [IOException]（不是 RuntimeException）。不加 `@Throws`
   * 是为了让 Java 调用方无需声明受检异常即可编译（与 Kotlin 侧语义一致）。
   */
  @JvmStatic
  fun requireNetwork(context: Context, operation: String) {
    if (!isNetworkAllowed(context)) {
      throw IOException("Ubuntu 网络策略已禁止网络操作：$operation")
    }
  }
}
