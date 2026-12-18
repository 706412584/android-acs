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
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.BuildAction
import org.appdevforall.codeonthego.plugins.extensions.BuildResult
import org.appdevforall.codeonthego.plugins.extensions.IModule
import org.appdevforall.codeonthego.plugins.extensions.IProject
import org.appdevforall.codeonthego.plugins.extensions.ProjectConfig
import org.appdevforall.codeonthego.plugins.extensions.ProjectExtension
import org.appdevforall.codeonthego.plugins.extensions.ProjectLanguage
import org.appdevforall.codeonthego.plugins.extensions.ProjectTemplate
import org.appdevforall.codeonthego.plugins.extensions.ProjectType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginProjectExtensionBridgeTest {

  private fun template(id: String, name: String = id) =
      ProjectTemplate(id, name, "desc", "cat", language = ProjectLanguage.KOTLIN)

  private fun action(id: String) =
      BuildAction(id, id, "desc", execute = { _, _ -> BuildResult(true) })

  private val project =
      object : IProject {
        override val name = "demo"
        override val rootDir = File("/tmp/demo")
        override val type = ProjectType.ANDROID_APP
        override fun getModules(): List<IModule> = emptyList()
        override fun getBuildFiles(): List<File> = emptyList()
      }

  private open class FakeExtension(
      private val templates: () -> List<ProjectTemplate> = { emptyList() },
      private val handles: (IProject) -> Boolean = { true },
      private val actions: () -> List<BuildAction> = { emptyList() },
      private val creation: (ProjectTemplate, ProjectConfig) -> Result<IProject> = { _, _ ->
        Result.failure(UnsupportedOperationException("not used"))
      },
  ) : ProjectExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() = Unit

    override fun canHandle(project: IProject): Boolean = handles(project)

    override fun getProjectTemplates(): List<ProjectTemplate> = templates()

    override fun createProject(
        template: ProjectTemplate,
        config: ProjectConfig,
    ): Result<IProject> = creation(template, config)

    override fun getBuildActions(): List<BuildAction> = actions()
  }

  @Test
  fun templatesAreNamespacedByPluginAndBlankIdsAreDropped() {
    val a = FakeExtension(templates = { listOf(template("starter"), template(" ")) })
    val b = FakeExtension(templates = { listOf(template("starter")) })

    val result =
        PluginProjectExtensionBridge.templatesOf(listOf("plugin.a" to a, "plugin.b" to b))

    assertEquals(
        listOf("plugin.plugin.a.starter", "plugin.plugin.b.starter"),
        result.map { it.namespacedId },
    )
  }

  @Test
  fun aThrowingTemplateSourceDoesNotHideOtherPlugins() {
    val bad =
        FakeExtension(
            templates = { throw IllegalStateException("boom") },
        )
    val good = FakeExtension(templates = { listOf(template("starter")) })

    val result = PluginProjectExtensionBridge.templatesOf(listOf("bad" to bad, "good" to good))

    assertEquals(listOf("plugin.good.starter"), result.map { it.namespacedId })
  }

  @Test
  fun duplicateTemplateIdsWithinOnePluginKeepTheFirstOccurrence() {
    val plugin =
        FakeExtension(
            templates = { listOf(template("starter", "first"), template("starter", "second")) },
        )

    val result = PluginProjectExtensionBridge.templatesOf(listOf("p" to plugin))

    assertEquals(listOf("first"), result.map { it.template.name })
  }

  @Test
  fun buildActionsOnlyComeFromExtensionsThatHandleTheProject() {
    val yes = FakeExtension(actions = { listOf(action("assemble"), action("")) })
    val no = FakeExtension(handles = { false }, actions = { listOf(action("ignored")) })
    val throwsInHandle =
        FakeExtension(
            handles = { throw IllegalStateException("boom") },
            actions = { listOf(action("ignored")) },
        )
    val throwsInActions =
        FakeExtension(actions = { throw IllegalStateException("boom") })

    val result =
        PluginProjectExtensionBridge.buildActionsOf(
            listOf(
                "yes" to yes,
                "no" to no,
                "throwsHandle" to throwsInHandle,
                "throwsActions" to throwsInActions,
            ),
            project,
        )

    assertEquals(listOf("yes:assemble"), result.map { "${it.pluginId}:${it.action.id}" })
  }

  @Test
  fun createProjectTurnsThrownExceptionsIntoFailures() {
    val ok =
        FakeExtension(creation = { _, _ -> Result.success(project) })
    val throws =
        FakeExtension(creation = { _, _ -> throw IllegalStateException("boom") })
    val config =
        ProjectConfig(
            name = "demo",
            packageName = "com.example.demo",
            targetDir = File("/tmp/demo"),
            minSdkVersion = 26,
            targetSdkVersion = 34,
            language = ProjectLanguage.KOTLIN,
        )

    val okTemplate =
        PluginProjectExtensionBridge.PluginProjectTemplate("p", ok, template("starter"))
    val badTemplate =
        PluginProjectExtensionBridge.PluginProjectTemplate("p", throws, template("starter"))

    assertTrue(PluginProjectExtensionBridge.createProject(okTemplate, config).isSuccess)
    val failure = PluginProjectExtensionBridge.createProject(badTemplate, config)
    assertTrue(failure.isFailure)
    assertEquals("boom", failure.exceptionOrNull()?.message)
  }
}
