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

import android.view.KeyEvent
import com.tom.rv2ide.actions.commands.Command
import com.tom.rv2ide.actions.commands.CommandArgumentValidation
import com.tom.rv2ide.actions.commands.CommandArguments
import com.tom.rv2ide.actions.commands.CommandContext
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * 描述按键到达的界面。
 *
 * @property screen 界面本身的上下文，例如 [ShortcutContext.EDITOR]。
 * @property hasModal 是否有对话框覆盖界面；此时只有全局与模态绑定生效。
 * @property focusIsTextInput 文本输入框是否有焦点。
 */
data class KeyDispatchRequest(
    val screen: ShortcutContext,
    val hasModal: Boolean,
    val focusIsTextInput: Boolean,
)

/**
 * 通过 [Keymap] 把按键转成命令执行。
 *
 * <p>移植自 CoGo 的 `shortcuts/KeyShortcutDispatcher.kt`。
 *
 * @param keymap 每次分发时提供要查询的 keymap。
 * @param commands 把绑定目标解析为命令；没有对应 ID 时返回 null。
 */
class KeyShortcutDispatcher(
    private val keymap: () -> Keymap,
    private val commands: (String) -> Command?,
) {

  private val reportedInvalidBindings = ConcurrentHashMap.newKeySet<Keybinding>()

  /**
   * 若 [event] 是一次按键的首次按下则处理；抬起、自动重复以及按着 AltGr 的按键都忽略。
   *
   * @return 若命令已执行且事件被消费则返回 true。
   */
  fun dispatch(
      event: KeyEvent,
      request: KeyDispatchRequest,
      context: () -> CommandContext,
  ): Boolean {
    if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return false
    // 不少布局用 AltGr 输入字符；把它当成普通键匹配会吞掉字符输入。
    if (event.metaState and KeyEvent.META_ALT_RIGHT_ON != 0) return false
    return dispatch(Keystroke.from(event), request, context)
  }

  /**
   * 在 [request] 激活的上下文中，执行绑定到 [stroke] 的排序最靠前的可用命令。
   *
   * <p>目标未知或参数未通过命令 schema 校验的候选会被跳过。[context] 最多构造一次，且只在
   * 确有候选需要时才构造。
   *
   * @return 若命令已执行则返回 true。
   */
  fun dispatch(
      stroke: Keystroke,
      request: KeyDispatchRequest,
      context: () -> CommandContext,
  ): Boolean {
    val candidates = keymap().candidates(stroke, activeContexts(request), request.focusIsTextInput)
    val commandContext by lazy(LazyThreadSafetyMode.NONE, context)
    for (binding in candidates) {
      val command = commands(binding.target)
      if (command == null) {
        log.warn("No command or action found for key binding target={}", binding.target)
        continue
      }
      val arguments = validArguments(command, binding) ?: continue
      if (command.isEnabled(commandContext, arguments)) {
        log.info("Shortcut {} -> {}", binding.target, command.id)
        command.run(commandContext, arguments)
        return true
      }
    }
    return false
  }

  private fun activeContexts(request: KeyDispatchRequest): Set<ShortcutContext> =
      if (request.hasModal) {
        setOf(ShortcutContext.APP_GLOBAL, ShortcutContext.MODAL)
      } else {
        setOf(ShortcutContext.APP_GLOBAL, request.screen)
      }

  private fun validArguments(
      command: Command,
      binding: Keybinding,
  ): CommandArguments? =
      when (val validation = command.argumentSchema.validate(binding.rawArguments)) {
        is CommandArgumentValidation.Valid -> validation.arguments

        is CommandArgumentValidation.Invalid -> {
          if (reportedInvalidBindings.add(binding)) {
            log.warn("Skipping key binding for {}: {}", binding.target, validation.reason)
          }
          null
        }
      }

  private companion object {
    private val log = LoggerFactory.getLogger(KeyShortcutDispatcher::class.java)
  }
}
