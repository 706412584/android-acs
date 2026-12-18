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

package com.tom.rv2ide.editor.language.treesitter.internal

import com.tom.rv2ide.editor.language.treesitter.TSLanguageRegistry
import com.tom.rv2ide.editor.language.treesitter.TreeSitterLanguage
import java.util.concurrent.ConcurrentHashMap

/**
 * Default implementation of [TSLanguageRegistry].
 *
 * @author Akash Yadav
 */
class TSLanguageRegistryImpl : TSLanguageRegistry {

  private val registry =
      ConcurrentHashMap<String, TreeSitterLanguage.Factory<out TreeSitterLanguage>>()

  override fun <T : TreeSitterLanguage> register(
      fileType: String,
      factory: TreeSitterLanguage.Factory<T>,
  ) {
    val older = registry.put(fileType, factory)
    if (older != null) {
      registry[fileType] = older
      throw TSLanguageRegistry.AlreadyRegisteredException(fileType)
    }
  }

  override fun hasLanguage(fileType: String): Boolean {
    return registry.containsKey(fileType)
  }

  override fun <T : TreeSitterLanguage> registerIfNeeded(
      fileType: String,
      factory: TreeSitterLanguage.Factory<T>,
  ): Boolean {
    return registry.putIfAbsent(fileType, factory) == null
  }

  override fun <T : TreeSitterLanguage> unregister(
      fileType: String,
      factory: TreeSitterLanguage.Factory<T>,
  ): Boolean {
    return registry.remove(fileType, factory)
  }

  @Suppress("UNCHECKED_CAST")
  override fun <T : TreeSitterLanguage> getFactory(
      fileType: String
  ): TreeSitterLanguage.Factory<T> {
    return (registry[fileType] ?: throw TSLanguageRegistry.NotRegisteredException(fileType))
        as TreeSitterLanguage.Factory<T>
  }

  override fun destroy() {
    registry.clear()
  }
}
