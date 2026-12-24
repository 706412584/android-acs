package org.appdevforall.codeonthego.plugins.manager.core

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.app.BaseApplication
import com.tom.rv2ide.preferences.internal.GeneralPreferences
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import org.appdevforall.codeonthego.plugins.manager.services.IdeEditorServiceImpl
import org.appdevforall.codeonthego.plugins.services.IdeProjectManipulationService
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 01 P1：`IdeProjectManipulationService` 按插件权限与编辑器当前打开项目构造；
 * 没有 `project.structure` 的插件抛 `SecurityException`，没有打开项目时返回 false 且不改文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class PluginManagerProjectManipulationTest {
  private lateinit var project: File

  @Before
  fun setUp() {
    project = Files.createTempDirectory("proj").toFile()
    File(project, "app").mkdirs()
    File(project, "app/build.gradle.kts").writeText("dependencies {\n}\n")
  }

  @After
  fun tearDown() {
    forgetPluginManager()
    runCatching { ProjectManagerImpl.getInstance().closeSession() }
    GeneralPreferences.lastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
    project.deleteRecursively()
  }

  @Test
  fun `each plugin gets a service with its own permission bound to the editor project`() {
    openInEditor(project)
    val allowed = load("allowed", "project.structure")
    val denied = load("denied", "filesystem.read")

    assertThat(allowed.addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isTrue()
    assertThat(File(project, "app/build.gradle.kts").readText()).contains("implementation(\"c:d:2\")")

    val failure =
      runCatching { denied.addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts") }
        .exceptionOrNull()
    assertThat(failure).isInstanceOf(SecurityException::class.java)
  }

  @Test
  fun `no open project returns false without touching files`() {
    pluginManager().setEditorProvider(null)
    val service = load("p", "project.structure")

    assertThat(service.addDependency("implementation(\"c:d:2\")", "app/build.gradle.kts")).isFalse()
    assertThat(File(project, "app/build.gradle.kts").readText()).isEqualTo("dependencies {\n}\n")
  }

  private fun openInEditor(dir: File) {
    ProjectManagerImpl.getInstance().openSession(dir)
    GeneralPreferences.lastOpenedProject = dir.absolutePath
    pluginManager().setEditorProvider(OpenEditor)
  }

  private fun load(
    id: String,
    permissions: String,
  ): IdeProjectManipulationService {
    val file = fakePlugin(File(RuntimeEnvironment.getApplication().filesDir, "plugins/$id.cgp"), id, permissions)
    val result = pluginManager().loadPlugin(file)
    assertThat(result.isSuccess).isTrue()
    val plugin = pluginManager().getPlugin(id) as NoopPlugin
    return checkNotNull(plugin.context.services.get(IdeProjectManipulationService::class.java))
  }

  private fun fakePlugin(
    file: File,
    id: String,
    permissions: String,
  ): File {
    file.parentFile?.mkdirs()
    ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("classes.dex")) }
    val info =
      PackageInfo().apply {
        packageName = "org.example.$id"
        applicationInfo =
          ApplicationInfo().apply {
            metaData =
              Bundle().apply {
                putString("plugin.id", id)
                putString("plugin.main_class", NoopPlugin::class.java.name)
                putString("plugin.permissions", permissions)
              }
          }
      }
    shadowOf(RuntimeEnvironment.getApplication().packageManager)
      .setPackageArchiveInfo(file.absolutePath, info)
    return file
  }

  private object OpenEditor : IdeEditorServiceImpl.EditorProvider {
    override fun getCurrentFile(): File? = null

    override fun getOpenFiles(): List<File> = emptyList()

    override fun isFileOpen(file: File): Boolean = false

    override fun getCurrentSelection(): String? = null
  }
}
