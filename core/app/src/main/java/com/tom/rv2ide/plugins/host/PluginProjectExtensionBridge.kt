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

import org.appdevforall.codeonthego.plugins.extensions.BuildAction
import org.appdevforall.codeonthego.plugins.extensions.IProject
import org.appdevforall.codeonthego.plugins.extensions.ProjectConfig
import org.appdevforall.codeonthego.plugins.extensions.ProjectExtension
import org.appdevforall.codeonthego.plugins.extensions.ProjectTemplate
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.slf4j.LoggerFactory

/**
 * 01 P2：`ProjectExtension` 宿主桥（插件贡献项目模板与构建动作）。
 *
 * <p>提供不依赖 Android UI 的聚合/创建/构建动作查询；向导模板列表与项目创建入口的接线
 * 由后续 UI 工作调用这里（与 `.cgt` 模板共存：插件模板 id 使用 `plugin.<pluginId>.<id>` 命名空间）。
 * 每个插件调用单独隔离异常，一个插件抛错不影响其它插件或宿主。
 */
object PluginProjectExtensionBridge {

  private val log = LoggerFactory.getLogger(PluginProjectExtensionBridge::class.java)

  data class PluginProjectTemplate(
      val pluginId: String,
      val extension: ProjectExtension,
      val template: ProjectTemplate,
  ) {
    /** 带插件命名空间的稳定模板 id，避免与内置/其它插件模板冲突。 */
    val namespacedId: String
      get() = "plugin.$pluginId.${template.id}"
  }

  data class PluginBuildAction(
      val pluginId: String,
      val extension: ProjectExtension,
      val action: BuildAction,
  )

  /** 收集所有已启用插件的项目模板（跳过单个插件异常/空 id）。 */
  @JvmStatic
  fun listTemplates(manager: PluginManager?): List<PluginProjectTemplate> {
    val mgr = manager ?: return emptyList()
    val extensions =
        mgr.getEnabledProjectExtensions().map { extension ->
          val pluginId =
              runCatching { mgr.getPluginIdForInstance(extension) }.getOrNull()
                  ?: extension.javaClass.name
          pluginId to extension
        }
    return templatesOf(extensions)
  }

  /** [listTemplates] 的纯聚合部分，便于不依赖 [PluginManager] 的测试。 */
  @JvmStatic
  fun templatesOf(extensions: List<Pair<String, ProjectExtension>>): List<PluginProjectTemplate> {
    val result = mutableListOf<PluginProjectTemplate>()
    for ((pluginId, extension) in extensions) {
      val templates =
          runCatching { extension.getProjectTemplates() }.getOrElse {
            log.warn("Project extension from plugin {} failed to list templates", pluginId, it)
            emptyList()
          }
      templates
          .filter { it.id.isNotBlank() }
          .forEach { template -> result += PluginProjectTemplate(pluginId, extension, template) }
    }
    return result.distinctBy { it.namespacedId }
  }

  /** 按命名空间 id 查找模板。 */
  @JvmStatic
  fun findTemplate(
      manager: PluginManager?,
      namespacedId: String,
  ): PluginProjectTemplate? = listTemplates(manager).firstOrNull { it.namespacedId == namespacedId }

  /** 调用模板所属插件创建项目；异常转为 [Result.failure]，不向宿主抛出。 */
  @JvmStatic
  fun createProject(
      template: PluginProjectTemplate,
      config: ProjectConfig,
  ): Result<IProject> =
      runCatching { template.extension.createProject(template.template, config).getOrThrow() }

  /** 某插件可对 [project] 执行的全部构建动作。 */
  @JvmStatic
  fun getBuildActions(
      manager: PluginManager?,
      project: IProject,
  ): List<PluginBuildAction> {
    val mgr = manager ?: return emptyList()
    val extensions =
        mgr.getEnabledProjectExtensions().map { extension ->
          val pluginId =
              runCatching { mgr.getPluginIdForInstance(extension) }.getOrNull()
                  ?: extension.javaClass.name
          pluginId to extension
        }
    return buildActionsOf(extensions, project)
  }

  /** [getBuildActions] 的纯聚合部分，便于不依赖 [PluginManager] 的测试。 */
  @JvmStatic
  fun buildActionsOf(
      extensions: List<Pair<String, ProjectExtension>>,
      project: IProject,
  ): List<PluginBuildAction> {
    val result = mutableListOf<PluginBuildAction>()
    for ((pluginId, extension) in extensions) {
      val handles =
          runCatching { extension.canHandle(project) }.getOrElse {
            log.warn("Project extension from plugin {} failed in canHandle", pluginId, it)
            false
          }
      if (!handles) continue
      val actions =
          runCatching { extension.getBuildActions() }.getOrElse {
            log.warn("Project extension from plugin {} failed to list build actions", pluginId, it)
            emptyList()
          }
      actions.filter { it.id.isNotBlank() }.forEach { result += PluginBuildAction(pluginId, extension, it) }
    }
    return result
  }
}
