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
package com.tom.rv2ide.shortcuts

import androidx.activity.ComponentActivity
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.tom.rv2ide.actions.commands.CommandRegistry
import com.tom.rv2ide.resources.R
import com.tom.rv2ide.utils.flashError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("KeymapActivitySupport")

/** 构造所有 Activity 共用的分发器，每次从 [store] 读取当前生效的 keymap。 */
fun keyShortcutDispatcherFor(store: KeymapStore): KeyShortcutDispatcher =
    KeyShortcutDispatcher({ store.keymap }, CommandRegistry.instance::find)

/**
 * 在后台线程重载 [store]，把发现的每个问题写入日志，并闪示第一个错误。
 *
 * <p>keymap 文件未变时开销极小，因此可以在每次 resume 与文档保存时安全调用。
 */
fun ComponentActivity.reloadKeymap(store: KeymapStore) {
  lifecycleScope.launch(Dispatchers.IO) {
    val fileName = store.userFile()?.name ?: return@launch
    val report = store.reloadIfChanged() ?: return@launch
    val first = report.problems.firstOrNull() ?: return@launch
    report.problems.forEach { log.warn("{}: {}", fileName, it.message) }
    withContext(Dispatchers.Main) {
      val activity = this@reloadKeymap
      if (!activity.isFinishing && !activity.isDestroyed) {
        activity.flashError(
            activity.getString(R.string.msg_keymap_file_problem, fileName, first.message),
        )
      }
    }
  }
}

/**
 * 当前 Activity 是否有可见的 [DialogFragment]。
 *
 * <p>普通 `AlertDialog` 在独立窗口，不会进入 Activity 的按键分发，因此这里只检查
 * DialogFragment，对应 `MODAL` 上下文的语义。
 */
fun FragmentActivity.hasVisibleModal(): Boolean =
    supportFragmentManager.fragments.any { it is DialogFragment && it.isVisible }
