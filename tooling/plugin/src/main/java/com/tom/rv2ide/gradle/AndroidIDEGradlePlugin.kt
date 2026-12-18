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
package com.tom.rv2ide.gradle

import com.tom.rv2ide.tooling.api.LogSenderConfig.PROPERTY_LOGSENDER_ENABLED
import com.tom.rv2ide.tooling.api.QuickBuildConfig.PROPERTY_QUICK_BUILD_ENABLED
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.logging.Logging

/**
 * Gradle Plugin for projects built in AndroidIDE.
 *
 * @author Akash Yadav
 */
class AndroidIDEGradlePlugin : Plugin<Project> {

  companion object {

    private val logger = Logging.getLogger(AndroidIDEGradlePlugin::class.java)

    /**
     * Quick Build 插件类名。按类名反射 apply，而不是 `::class` 字面量引用：
     * 它的类只在该属性开启时才加载（触碰到较新的 AGP API），这样在旧 AGP 工程上
     * 关闭 Quick Build 时不会因为类加载失败而连累普通构建。
     */
    private const val QUICK_BUILD_PLUGIN_CLASS = "com.tom.rv2ide.gradle.QuickBuildPlugin"
  }

  override fun apply(target: Project) {
    if (target.isTestEnv) {
      logger.lifecycle("Applying ${javaClass.simpleName} to project '${target.path}'")
    }

    target.run {
      val isLogSenderEnabled =
          if (hasProperty(PROPERTY_LOGSENDER_ENABLED)) {
            property(PROPERTY_LOGSENDER_ENABLED).toString().toBoolean()
          } else {
            // enabled by default
            true
          }

      if (plugins.hasPlugin(APP_PLUGIN)) {

        if (isLogSenderEnabled) {
          logger.info("Trying to apply LogSender plugin to project '${project.path}'")
          pluginManager.apply(LogSenderPlugin::class.java)
        } else {
          logger.warn(
              "LogSender is disabled. Dependency will not be added to project '${project.path}'."
          )
        }

        if (findProperty(PROPERTY_QUICK_BUILD_ENABLED) == "true") {
          logger.lifecycle("Applying Quick Build plugin to project '${project.path}'")
          pluginManager.apply(Class.forName(QUICK_BUILD_PLUGIN_CLASS))
        }
      }
    }
  }
}
