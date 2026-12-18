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

import com.tom.rv2ide.actions.commands.CommandRegistry
import com.tom.rv2ide.utils.Environment
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 键位子系统的进程级持有者（ACS 无 DI 容器，用 object 替代 CoGo 的 Koin 单例）。
 *
 * <p>必须在 `Environment.init(...)`（[com.tom.rv2ide.app.BaseApplication] 的 `onCreate`）
 * 之后首次访问；`userFileProvider` 在调用时才读取 `Environment.ANDROIDIDE_HOME`，因此即使
 * 提前构造 [store] 也不会拿到 null 路径。
 */
object KeymapHolder {

  /** 应用级协程作用域，供需要跨越界面生命周期的命令（例如创建键位文件）使用。 */
  val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** 当前 keymap 存储；用户键位文件位于 `~/.androidide/keybindings.json`。 */
  val store: KeymapStore by lazy {
    KeymapStore(
        userFileProvider = { Environment.ANDROIDIDE_HOME?.let { File(it, "keybindings.json") } },
        defaults = DefaultKeymap.layer(),
        parser = KeymapFileParser(CommandRegistry.instance::find),
        // 03 Phase 4：defaults < plugin layers < user；插件加载/状态变化后调用 refreshPluginLayers()。
        pluginLayers = { PluginKeymapBridge.keymapLayers() },
    )
  }

  /** 供编辑器/主屏 Activity 共用的按键分发器。 */
  val dispatcher: KeyShortcutDispatcher by lazy { keyShortcutDispatcherFor(store) }

  /**
   * 插件贡献变化后刷新键位：重建插件动作命令并重算 keymap（03 Phase 4）。
   * 不触碰用户 keymap 文件，可在任意线程调用。
   */
  @JvmStatic
  fun refreshPluginLayers() {
    PluginKeymapBridge.refresh()
    store.reloadPluginLayers()
  }
}
