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

import java.io.File
import org.appdevforall.codeonthego.plugins.manager.services.PluginWorkspaceEvents
import org.slf4j.LoggerFactory

/**
 * 01 P1：把编辑器的工作区事件（项目打开/关闭、文件保存）转报给插件宿主。
 *
 * <p>单一入口负责容错与日志：插件监听器抛异常或宿主未初始化都不能影响编辑器本身。多标签页
 * 下由 [PluginWorkspaceEvents] 自行处理「切换项目先报旧关闭」与重复打开去重；本对象只记住
 * 最近一次打开的规范化目录，供关闭项目时按原样回报（close 比较给定目录，不访问磁盘）。
 */
object PluginWorkspaceReporter {

  private val log = LoggerFactory.getLogger(PluginWorkspaceReporter::class.java)

  private val lock = Any()

  @Volatile private var openedDir: File? = null

  /**
   * 项目已在编辑器中打开（或切换到了新项目）。
   *
   * @return 插件侧记录的规范化目录；上报失败返回 null（不抛）。
   */
  @JvmStatic
  fun projectOpened(projectDir: File): File? =
      synchronized(lock) {
        try {
          val dir = PluginWorkspaceEvents.getInstance().projectOpened(projectDir)
          openedDir = dir
          log.info("Plugin workspace event: project opened '{}'", dir.absolutePath)
          dir
        } catch (t: Throwable) {
          log.error("Failed to report a project open to plugins", t)
          null
        }
      }

  /** 项目已关闭（编辑器退出/关闭项目）。只报最近一次打开的目录。 */
  @JvmStatic
  fun projectClosed() =
      synchronized(lock) {
        val dir = openedDir ?: return@synchronized
        openedDir = null
        try {
          PluginWorkspaceEvents.getInstance().projectClosed(dir)
          log.info("Plugin workspace event: project closed '{}'", dir.absolutePath)
        } catch (t: Throwable) {
          log.error("Failed to report a project close to plugins", t)
        }
      }

  /** 文件已写入磁盘。 */
  @JvmStatic
  fun fileSaved(file: File) {
    try {
      PluginWorkspaceEvents.getInstance().fileSaved(file)
      log.info("Plugin workspace event: file saved '{}'", file.absolutePath)
    } catch (t: Throwable) {
      log.error("Failed to report a file save to plugins", t)
    }
  }
}
