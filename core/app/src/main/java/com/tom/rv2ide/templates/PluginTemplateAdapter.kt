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
package com.tom.rv2ide.templates

import android.content.Context
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.plugins.host.PluginProjectExtensionBridge
import com.tom.rv2ide.templates.android.Template
import com.tom.rv2ide.templates.android.TemplateOptions
import com.tom.rv2ide.templates.preferences.Options
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.extensions.ProjectConfig
import org.appdevforall.codeonthego.plugins.extensions.ProjectLanguage

/**
 * 01 P2：把插件 `ProjectExtension` 贡献的 [ProjectTemplate][org.appdevforall.codeonthego.plugins.extensions.ProjectTemplate]
 * 适配成新建项目向导使用的 [Template]。
 *
 * <p>模板 id 使用插件命名空间 `plugin.<pluginId>.<templateId>`（与 [PluginProjectExtensionBridge] 一致），
 * 创建时把向导的 `TemplateOptions` 映射为插件契约的 [ProjectConfig]，再调用插件
 * `createProject`；失败时回调 false，由 [TemplateProjectCreator] 清理半成品目录。
 */
class PluginTemplateAdapter(
    internal val pluginTemplate: PluginProjectExtensionBridge.PluginProjectTemplate,
) : Template {

  private val delegate get() = pluginTemplate.template

  override val displayName: String
    get() = delegate.name.ifBlank { delegate.id }

  override val description: String
    get() = delegate.description

  override val templateId: String
    get() = pluginTemplate.namespacedId

  override val templateKind: String
    get() = "android"

  override val supportedLanguages: List<String>
    get() =
        when (delegate.language) {
          ProjectLanguage.JAVA -> listOf("java")
          ProjectLanguage.KOTLIN -> listOf("kotlin")
          ProjectLanguage.BOTH -> listOf("kotlin", "java")
        }

  override val templateType: Template.TemplateType
    get() = Template.TemplateType.OTHER

  override fun configureOptions() {
    Options.resetToDefaults()
  }

  override suspend fun create(
      context: Context,
      listener: AtcInterface.TemplateCreationListener?,
      options: TemplateOptions,
  ) {
    val projectDir = File(options.saveLocation, options.projectName)
    val config =
        ProjectConfig(
            name = options.projectName,
            packageName = options.packageId,
            targetDir = projectDir,
            minSdkVersion = options.minSdk,
            targetSdkVersion = Options.OPT_COMPILE_SDK.coerceAtLeast(options.minSdk),
            language = toProjectLanguage(options.languageType),
        )
    val result =
        withContext(Dispatchers.IO) {
          PluginProjectExtensionBridge.createProject(pluginTemplate, config)
        }
    result.fold(
        onSuccess = { project ->
          withContext(Dispatchers.Main) {
            listener?.onTemplateCreated(
                true,
                "Created ${options.projectName}",
                project.rootDir.takeIf { it.isDirectory } ?: projectDir,
            )
          }
        },
        onFailure = { error ->
          withContext(Dispatchers.Main) {
            // 必须走 3 参回调：TemplateProjectCreator 只在 3 参失败分支清理半成品目录。
            listener?.onTemplateCreated(
                false,
                error.message?.takeIf { it.isNotBlank() } ?: "Plugin template creation failed",
                null,
            )
          }
        },
    )
  }

  private fun toProjectLanguage(language: LanguageType): ProjectLanguage =
      if (language == LanguageType.JAVA) ProjectLanguage.JAVA else ProjectLanguage.KOTLIN
}
