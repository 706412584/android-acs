package org.appdevforall.codeonthego.actions

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks sidebar slots reserved by plugins.
 *
 * <p>ACS 侧栏由 [com.tom.rv2ide.actions.ActionsRegistry] 驱动；首期只保留槽位计数与幂等释放
 * 语义，真正的动作注册由 app 层的 PluginSidebarBridge 负责。
 */
object SidebarSlotManager {
  private val reserved = ConcurrentHashMap<String, Int>()

  @JvmStatic
  fun reservePluginSlots(
      pluginId: String,
      count: Int,
  ) {
    if (count > 0) reserved[pluginId] = count
  }

  @JvmStatic
  fun releasePluginSlots(pluginId: String) {
    reserved.remove(pluginId)
  }

  @JvmStatic
  fun reservedSlots(pluginId: String): Int = reserved[pluginId] ?: 0

  @JvmStatic
  fun getTotalItemCount(): Int = reserved.values.sum()

  @JvmStatic
  fun getDeclaredSlots(pluginId: String): Int = reserved[pluginId] ?: 0
}
