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
package com.tom.rv2ide.shortcuts

import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import com.tom.rv2ide.actions.commands.CommandRegistry
import org.appdevforall.codeonthego.plugins.extensions.MenuItem
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.slf4j.LoggerFactory

/**
 * 03 Phase 4：插件贡献的菜单/工具栏动作 → 命令与键位层。
 *
 * <p>插件通过 `UIExtension.getMainMenuItems()` / `getToolbarActions()` 声明的动作以
 * `plugin.<pluginId>.<itemId>` 作为命令 ID 注册到 [CommandRegistry]，因此：
 * - `UIExtension.MenuItem.shortcut` 作为插件层默认键位进入 [KeymapStore.pluginLayers]；
 * - 用户在 `keybindings.json` 里可以直接绑定这些 ID（无需插件声明 shortcut）。
 *
 * <p>层顺序由 [Keymap.compose] 决定：defaults < plugin layers < user；用户层的 `-` 解绑可以
 * 移除插件层绑定。插件禁用/卸载后 [refresh] 会注销命令并移除其层，不会留下残留引用。
 *
 * <p>动作回调由插件提供、按 `MenuItem.action` / `ToolbarAction.action` 在调用线程执行；
 * 单个插件抛错只记录日志，不影响其它插件与宿主。
 */
object PluginKeymapBridge {

  private val log = LoggerFactory.getLogger(PluginKeymapBridge::class.java)

  const val COMMAND_PREFIX = "plugin."
  const val LAYER_PREFIX = "plugin:"

  /** 一个插件动作对应的命令绑定（数据与回调的不可变快照）。 */
  data class PluginActionBinding(
      val pluginId: String,
      val itemId: String,
      val title: String,
      val shortcut: String?,
      val isEnabled: Boolean,
      val enabledProvider: (() -> Boolean)?,
      val action: () -> Unit,
  ) {
    val commandId: String
      get() = "$COMMAND_PREFIX$pluginId.$itemId"

    fun isCurrentlyEnabled(): Boolean =
        try {
          enabledProvider?.invoke() ?: isEnabled
        } catch (t: Throwable) {
          log.warn("Plugin action enabled provider failed for {}", commandId, t)
          false
        }

    fun invoke() {
      try {
        action()
      } catch (t: Throwable) {
        log.error("Plugin action failed: {}", commandId, t)
      }
    }
  }

  @Volatile private var bindings: List<PluginActionBinding> = emptyList()

  @Volatile private var registeredCommandIds: Set<String> = emptySet()

  /** 当前启用的插件动作绑定（最近一次 [refresh] 的快照）。 */
  @JvmStatic
  fun bindings(): List<PluginActionBinding> = bindings

  /**
   * 重建插件动作绑定与命令注册表，供插件加载/启用/禁用/卸载后调用。
   *
   * <p>先注销上一次注册的插件命令，再注册当前启用的动作；如果同 ID 的 action 已存在
   * （例如宿主 UI 以后把插件动作注册为 [com.tom.rv2ide.actions.ActionItem]），
   * [CommandRegistry.register] 会拒绝注册，此时键位仍会通过 action 回退解析。
   */
  @JvmStatic
  fun refresh() {
    val current = collectFromPlugins()
    bindings = current

    val registry = CommandRegistry.instance
    registeredCommandIds.forEach(registry::unregister)
    val next = mutableSetOf<String>()
    for (binding in current) {
      if (registry.register(PluginActionCommand(binding))) {
        next += binding.commandId
      }
    }
    registeredCommandIds = next
    log.info("Plugin keymap actions refreshed: {} bindings, {} commands", current.size, next.size)
  }

  /** 按插件与菜单项 ID 查找绑定；未找到返回 null。 */
  @JvmStatic
  fun find(
      pluginId: String,
      itemId: String,
  ): PluginActionBinding? = bindings.firstOrNull { it.pluginId == pluginId && it.itemId == itemId }

  /** 执行指定插件动作；返回是否找到并执行。 */
  @JvmStatic
  fun invoke(
      pluginId: String,
      itemId: String,
  ): Boolean {
    val binding = find(pluginId, itemId) ?: return false
    binding.invoke()
    return true
  }

  /** 当前插件层（按 pluginId 排序，保证多层时的覆盖顺序稳定）。 */
  @JvmStatic
  fun keymapLayers(): List<KeymapLayer> = buildLayers(bindings)

  internal fun buildLayers(bindings: List<PluginActionBinding>): List<KeymapLayer> =
      bindings
          .groupBy { it.pluginId }
          .toSortedMap()
          .map { (pluginId, pluginBindings) ->
            val entries =
                pluginBindings.mapNotNull { binding ->
                  val shortcut = binding.shortcut ?: return@mapNotNull null
                  val sequence = parseShortcut(shortcut) ?: return@mapNotNull null
                  KeymapEntry.Add(
                      Keybinding(
                          sequence = sequence,
                          target = binding.commandId,
                          rawArguments = emptyMap(),
                          contexts = setOf(ShortcutContext.EDITOR),
                          firesInTextInput = false,
                      ),
                  )
                }
            KeymapLayer("$LAYER_PREFIX$pluginId", entries)
          }
          .filter { it.entries.isNotEmpty() }

  /**
   * 解析插件 `MenuItem.shortcut` 文本（如 `Ctrl+Shift+P` / `ctrl+shift+p` / `Ctrl Shift P`）。
   * 非法记法返回 null（调用方跳过该默认键位，动作本身仍可被用户手动绑定）。
   */
  internal fun parseShortcut(raw: String): KeySequence? {
    val compact =
        raw.trim()
            .replace(Regex("\\s*\\+\\s*"), "+")
            .replace(Regex("\\s+"), "+")
    if (compact.isEmpty()) return null
    return runCatching { KeystrokeNotation.parseSequence(compact) }.getOrNull()
  }

  private fun collectFromPlugins(): List<PluginActionBinding> {
    val manager = PluginManager.getInstance() ?: return emptyList()
    val result = mutableListOf<PluginActionBinding>()
    for (extension in manager.getEnabledUIExtensions()) {
      val pluginId =
          runCatching { manager.getPluginIdForInstance(extension) }.getOrNull()
              ?: extension.javaClass.name
      val menuItems =
          runCatching { extension.getMainMenuItems() }.getOrElse {
            log.warn("Failed to read main menu items from plugin {}", pluginId, it)
            emptyList()
          }
      menuItems.forEach { item -> addMenuItem(pluginId, item, result) }
      val toolbarActions =
          runCatching { extension.getToolbarActions() }.getOrElse {
            log.warn("Failed to read toolbar actions from plugin {}", pluginId, it)
            emptyList()
          }
      toolbarActions.forEach { action ->
        result +=
            PluginActionBinding(
                pluginId = pluginId,
                itemId = action.id,
                title = action.title,
                shortcut = null,
                isEnabled = action.isEnabled,
                enabledProvider = action.isEnabledProvider,
                action = action.action,
            )
      }
    }
    return result.distinctBy { it.commandId }
  }

  private fun addMenuItem(
      pluginId: String,
      item: MenuItem,
      out: MutableList<PluginActionBinding>,
  ) {
    out +=
        PluginActionBinding(
            pluginId = pluginId,
            itemId = item.id,
            title = item.title,
            shortcut = item.shortcut,
            isEnabled = item.isEnabled,
            enabledProvider = item.isEnabledProvider,
            action = item.action,
        )
    item.subItems.forEach { child -> addMenuItem(pluginId, child, out) }
  }

  private class PluginActionCommand(
      private val binding: PluginActionBinding,
  ) : Command {
    override val id: String
      get() = binding.commandId

    override val title: String
      get() = binding.title

    override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean =
        binding.isCurrentlyEnabled()

    override fun run(context: CommandContext, arguments: CommandArguments) {
      binding.invoke()
    }
  }
}
