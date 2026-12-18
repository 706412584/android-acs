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
package com.tom.rv2ide.plugins.host

import org.appdevforall.codeonthego.plugins.PluginLogger
import org.slf4j.LoggerFactory

/** 宿主传给插件管理器的日志器（slf4j 落到 IDE 日志设施）。 */
class AppPluginLogger(override val pluginId: String = "host") : PluginLogger {

  private val log = LoggerFactory.getLogger("Plugins")

  override fun debug(message: String) = log.debug("[{}] {}", pluginId, message)

  override fun debug(
      message: String,
      error: Throwable,
  ) = log.debug("[{}] {}", pluginId, message, error)

  override fun info(message: String) = log.info("[{}] {}", pluginId, message)

  override fun info(
      message: String,
      error: Throwable,
  ) = log.info("[{}] {}", pluginId, message, error)

  override fun warn(message: String) = log.warn("[{}] {}", pluginId, message)

  override fun warn(
      message: String,
      error: Throwable,
  ) = log.warn("[{}] {}", pluginId, message, error)

  override fun error(message: String) = log.error("[{}] {}", pluginId, message)

  override fun error(
      message: String,
      error: Throwable,
  ) = log.error("[{}] {}", pluginId, message, error)
}
