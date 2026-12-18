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

/**
 * [KeymapLayer] 中的一条指令。
 *
 * <p>移植自 CoGo 的 `shortcuts/Keymap.kt`。
 */
sealed interface KeymapEntry {

  /** 向 keymap 添加 [binding]。 */
  data class Add(val binding: Keybinding) : KeymapEntry

  /**
   * 移除更低层中同 [sequence]、同 [target] 的绑定。
   *
   * @property contexts 要移除的上下文；null 表示所有上下文。
   */
  data class Remove(
      val sequence: KeySequence,
      val target: String,
      val contexts: Set<ShortcutContext>?,
  ) : KeymapEntry
}

/** 一个有名字、有序的 [KeymapEntry] 列表，例如默认键位或用户覆盖层。 */
data class KeymapLayer(
    val name: String,
    val entries: List<KeymapEntry>,
)

/** 所有层应用移除指令后的绑定集合，可直接按键位排序。 */
class Keymap private constructor(
    private val bindings: List<PlacedKeybinding>,
) {

  private class PlacedKeybinding(
      val layerIndex: Int,
      val entryIndex: Int,
      val binding: Keybinding,
  )

  /**
   * 返回匹配 [stroke] 的绑定，最优先的在前。
   *
   * <p>只匹配单按键序列。排序规则：层（越后越优先）→ 覆盖的激活上下文具体度 → 条目顺序
   * （越后越优先）。
   */
  fun candidates(
      stroke: Keystroke,
      activeContexts: Set<ShortcutContext>,
      inTextInput: Boolean,
  ): List<Keybinding> =
      bindings
          .filter { it.matches(stroke, activeContexts, inTextInput) }
          .sortedWith(
              compareByDescending<PlacedKeybinding> { it.layerIndex }
                  .thenByDescending { it.bestContextPriority(activeContexts) }
                  .thenByDescending { it.entryIndex },
          )
          .map { it.binding }

  /** 当前生效的全部绑定（已应用移除指令），供设置页展示。 */
  fun activeBindings(): List<Keybinding> = bindings.map { it.binding }

  private fun PlacedKeybinding.matches(
      stroke: Keystroke,
      activeContexts: Set<ShortcutContext>,
      inTextInput: Boolean,
  ): Boolean {
    val strokes = binding.sequence.strokes
    return strokes.size == 1 &&
        strokes[0] == stroke &&
        binding.contexts.any { it in activeContexts } &&
        (!inTextInput || binding.firesInTextInput)
  }

  private fun PlacedKeybinding.bestContextPriority(activeContexts: Set<ShortcutContext>): Int =
      binding.contexts.filter { it in activeContexts }.maxOf { it.priority() }

  private fun ShortcutContext.priority(): Int =
      when (this) {
        ShortcutContext.APP_GLOBAL -> 0
        ShortcutContext.MAIN -> 1
        ShortcutContext.EDITOR -> 2
        ShortcutContext.MODAL -> 3
      }

  companion object {
    /**
     * 按从低到高的顺序合并 [layers]。
     *
     * <p>[KeymapEntry.Remove] 只影响比它所在层更低的绑定；被扣光上下文的绑定随之消失。
     */
    fun compose(layers: List<KeymapLayer>): Keymap {
      val placed =
          layers.flatMapIndexed { layerIndex, layer ->
            layer.entries.mapIndexedNotNull { entryIndex, entry ->
              (entry as? KeymapEntry.Add)?.let {
                PlacedKeybinding(layerIndex, entryIndex, it.binding)
              }
            }
          }
      val surviving =
          layers.foldIndexed(placed) { removerIndex, remaining, layer ->
            layer.entries
                .filterIsInstance<KeymapEntry.Remove>()
                .fold(remaining) { acc, remove -> applyRemoval(acc, removerIndex, remove) }
          }
      return Keymap(surviving)
    }

    private fun applyRemoval(
        bindings: List<PlacedKeybinding>,
        removerLayerIndex: Int,
        remove: KeymapEntry.Remove,
    ): List<PlacedKeybinding> =
        bindings.mapNotNull { placed ->
          val binding = placed.binding
          val affected =
              placed.layerIndex < removerLayerIndex &&
                  binding.sequence == remove.sequence &&
                  binding.target == remove.target
          if (!affected) return@mapNotNull placed
          val remaining =
              if (remove.contexts == null) emptySet() else binding.contexts - remove.contexts
          if (remaining == binding.contexts) {
            placed
          } else if (remaining.isEmpty()) {
            null
          } else {
            PlacedKeybinding(placed.layerIndex, placed.entryIndex, binding.copy(contexts = remaining))
          }
        }
  }
}
