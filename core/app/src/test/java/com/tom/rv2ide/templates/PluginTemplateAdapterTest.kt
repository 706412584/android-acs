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

import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.BuildAction
import org.appdevforall.codeonthego.plugins.extensions.IProject
import org.appdevforall.codeonthego.plugins.extensions.ProjectConfig
import org.appdevforall.codeonthego.plugins.extensions.ProjectExtension
import org.appdevforall.codeonthego.plugins.extensions.ProjectLanguage
import org.appdevforall.codeonthego.plugins.extensions.ProjectTemplate
import com.tom.rv2ide.plugins.host.PluginProjectExtensionBridge
import org.junit.Assert.assertEquals
import org.junit.Test

/** 01 P2：ProjectExtension 模板适配到向导 Template 的元数据映射。 */
class PluginTemplateAdapterTest {

  private class FakeExtension : ProjectExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() = Unit

    override fun canHandle(project: IProject): Boolean = true

    override fun getProjectTemplates(): List<ProjectTemplate> = emptyList()

    override fun createProject(template: ProjectTemplate, config: ProjectConfig): Result<IProject> =
        Result.failure(UnsupportedOperationException("not used"))

    override fun getBuildActions(): List<BuildAction> = emptyList()
  }

  private fun adapter(
      id: String = "starter",
      name: String = "Plugin Starter",
      description: String = "Starter template",
      language: ProjectLanguage = ProjectLanguage.KOTLIN,
  ): PluginTemplateAdapter {
    val template =
        ProjectTemplate(
            id = id,
            name = name,
            description = description,
            category = "android",
            language = language,
        )
    return PluginTemplateAdapter(
        PluginProjectExtensionBridge.PluginProjectTemplate("sample.plugin", FakeExtension(), template)
    )
  }

  @Test
  fun metadataUsesPluginNamespaceAndPluginTemplateFields() {
    val adapter = adapter()
    assertEquals("Plugin Starter", adapter.displayName)
    assertEquals("Starter template", adapter.description)
    assertEquals("plugin.sample.plugin.starter", adapter.templateId)
    assertEquals("android", adapter.templateKind)
    assertEquals(listOf("kotlin"), adapter.supportedLanguages)
  }

  @Test
  fun blankNameFallsBackToTemplateIdAndLanguagesFollowApiEnum() {
    assertEquals("starter", adapter(name = "  ").displayName)
    assertEquals(listOf("java"), adapter(language = ProjectLanguage.JAVA).supportedLanguages)
    assertEquals(setOf("kotlin", "java"), adapter(language = ProjectLanguage.BOTH).supportedLanguages.toSet())
  }
}
