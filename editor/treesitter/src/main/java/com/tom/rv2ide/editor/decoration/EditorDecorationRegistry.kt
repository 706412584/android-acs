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
package com.tom.rv2ide.editor.decoration

import org.appdevforall.codeonthego.plugins.extensions.EditorDecorationProvider

/**
 * 01 P2：进程级编辑器装饰提供者注册表。
 *
 * <p>与 CoGo `EditorDecorationRegistry` 同语义：app 层 [com.tom.rv2ide.plugins.host.EditorDecorationBridge]
 * 从插件管理器收集已启用插件提供的 [EditorDecorationProvider] 写入这里；tree-sitter 的
 * `LineSpansGenerator` 与纯文本/无语法文件的 [DecoratedPlainTextSpans] 都会读取并把返回的
 * 前景色区间叠加到基础高亮之上。编辑器本身不依赖插件管理器。
 */
object EditorDecorationRegistry {

  @Volatile
  private var providers: List<EditorDecorationProvider> = emptyList()

  /** 当前是否为深色主题；每次调用 provider.decorate 时传入。 */
  @Volatile
  @JvmField
  var isDark: Boolean = false

  /** 替换当前活跃的装饰提供者（空列表即完全关闭装饰）。 */
  @JvmStatic
  fun update(newProviders: List<EditorDecorationProvider>) {
    providers = newProviders
  }

  /** 当前活跃的装饰提供者。 */
  @JvmStatic
  fun providers(): List<EditorDecorationProvider> = providers
}
