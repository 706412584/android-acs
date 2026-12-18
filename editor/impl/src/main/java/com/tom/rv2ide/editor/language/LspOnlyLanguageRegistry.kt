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
package com.tom.rv2ide.editor.language

import java.util.concurrent.ConcurrentHashMap

/**
 * 01 P2：把「只有语言服务器、没有 tree-sitter 语法」的扩展名映射到服务器 ID。
 *
 * <p>编辑器为未知扩展名默认挂 `EmptyLanguage`（其 `requireAutoComplete` 是空操作，
 * 不会触发 LSP）。[com.tom.rv2ide.editor.ui.IDEEditor] 在建语言时先查本注册表，
 * 命中则挂 [LspOnlyLanguage]，补全/诊断/跳转/悬停/格式化才走服务器。
 *
 * <p>插件禁用/卸载时由 `PluginLanguageSupport` 注销对应映射，不残留服务器引用。
 */
object LspOnlyLanguageRegistry {

  private val serverIds = ConcurrentHashMap<String, String>()

  /** 为 [fileType]（不含点、大小写不敏感）注册服务器 ID；已被占用时返回 false。 */
  @JvmStatic
  fun register(fileType: String, serverId: String): Boolean {
    val key = fileType.lowercase()
    if (key.isEmpty()) return false
    return serverIds.putIfAbsent(key, serverId) == null
  }

  /** 仅当当前映射仍是 [serverId] 时移除（避免误删后来者的注册）。 */
  @JvmStatic
  fun unregister(fileType: String, serverId: String): Boolean =
      serverIds.remove(fileType.lowercase(), serverId)

  /** 该扩展名对应的服务器 ID，未注册返回 null。 */
  @JvmStatic
  fun serverIdFor(fileType: String): String? = serverIds[fileType.lowercase()]

  /** 全部已注册扩展名（测试/诊断用）。 */
  @JvmStatic
  fun fileTypes(): Set<String> = serverIds.keys.toSet()

  /** 清空全部映射（测试用）。 */
  @JvmStatic
  fun clear() {
    serverIds.clear()
  }
}
