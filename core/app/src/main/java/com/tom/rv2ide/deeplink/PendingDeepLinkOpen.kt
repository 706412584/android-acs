/*
 *  This file is part of AndroidIDE.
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
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.deeplink

import androidx.annotation.VisibleForTesting

/**
 * 进程级的一次性交接：某个编辑器实例无法原地处理深链（正在 finish、路径为空、视图已销毁）时，
 * 先记录目标项目与文件请求，等它真正 `onDestroy` 后再启动新实例。
 *
 * <p>不立即 startActivity，避免新 Intent 被重投递到垂死的旧实例。
 *
 * <p>ACS 无 Koin，使用进程级 `object`；`arm`/`drainArmedBy` 用 owner 身份令牌匹配，
 * 保证一个实例只消费自己 arm 的请求。不持有 Activity 引用（只比较身份，不反向引用）。
 */
object PendingDeepLinkOpen {
  @Volatile private var request: DeepLinkOpenRequest? = null

  @Volatile private var owner: Any? = null

  /** 记录 [owner] 确认的交接请求，覆盖更早的值。 */
  @Synchronized
  fun arm(owner: Any, request: DeepLinkOpenRequest) {
    this.owner = owner
    this.request = request
  }

  /** 仅当调用者就是 arm 的 [owner] 时返回并清空请求，否则返回 null。 */
  @Synchronized
  fun drainArmedBy(owner: Any): DeepLinkOpenRequest? {
    if (this.owner !== owner) {
      return null
    }
    val drained = request
    request = null
    this.owner = null
    return drained
  }

  @VisibleForTesting
  @Synchronized
  internal fun reset() {
    request = null
    owner = null
  }
}
