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

package com.tom.rv2ide.utils

import com.tom.rv2ide.activities.editor.EditorHandlerActivity
import java.lang.ref.WeakReference

/**
 * 当前存活的编辑器 Activity 的弱引用，供 [com.tom.rv2ide.deeplink] 判断深链应交给
 * 编辑器（`onNewIntent`）还是 MainActivity（冷启动）。
 *
 * <p>为什么不直接用 `EditorSessionRegistry`：它位于 `artificial.agent` 包且只判 `isDestroyed`，
 * 不判 `isFinishing`；而编辑器正在 finish 时仍把深链交给它会被丢弃。这里新建中立的
 * 弱引用登记，过滤 `isFinishing` / `isDestroyed`。
 *
 * <p>WeakReference 避免进程级对象强引用 Activity 泄漏。
 */
object EditorPresence {
  @Volatile private var ref: WeakReference<EditorHandlerActivity>? = null

  /** 编辑器 Activity 创建/回到前台时登记。 */
  @JvmStatic
  fun set(activity: EditorHandlerActivity) {
    ref = WeakReference(activity)
  }

  /** 编辑器 Activity 销毁时注销；比对实例防止误删重建后的新实例。 */
  @JvmStatic
  fun clear(activity: EditorHandlerActivity) {
    if (ref?.get() === activity) {
      ref = null
    }
  }

  /** 取当前可交接的存活编辑器实例；正在 finish 或已销毁时返回 null。 */
  @JvmStatic
  fun getLive(): EditorHandlerActivity? {
    val activity = ref?.get() ?: return null
    if (activity.isFinishing || activity.isDestroyed) {
      return null
    }
    return activity
  }
}
