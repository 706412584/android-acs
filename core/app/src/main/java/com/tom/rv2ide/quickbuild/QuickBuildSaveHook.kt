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

import com.tom.rv2ide.eventbus.events.editor.DocumentSaveEvent
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory

/**
 * 02 Quick Build：把编辑器保存事件转给当前 Quick Build 会话（`onFileSaved`）。
 *
 * <p>CoGo 是在编辑器 `saveAllResult`/单文件保存成功处显式调用
 * `sessionManager.onFileSaved()`；ACS 的保存路径分散（保存动作、自动保存、终端外部写由
 * watcher 捕获），这里订阅 EventBus 的 [DocumentSaveEvent]（编辑器保存时由
 * `dispatchDocumentSaveEvent` 发出）作为统一入口。会话未构建时不做任何事。
 */
object QuickBuildSaveHook {
  private val log = LoggerFactory.getLogger("QB-SaveHook")

  @Volatile private var registered = false

  fun ensureRegistered() {
    if (registered) return
    synchronized(this) {
      if (registered) return
      runCatching { EventBus.getDefault().register(this) }
          .onFailure { log.warn("Could not register Quick Build save hook", it) }
      registered = true
    }
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  fun onDocumentSaved(event: DocumentSaveEvent) {
    runCatching { QuickBuildGraph.sessionManagerOrNull?.onFileSaved() }
        .onFailure { log.warn("Quick Build save hook failed", it) }
  }
}
