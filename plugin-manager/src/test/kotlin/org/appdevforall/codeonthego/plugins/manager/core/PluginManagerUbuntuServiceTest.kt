package org.appdevforall.codeonthego.plugins.manager.core

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.app.BaseApplication
import com.tom.rv2ide.preferences.internal.GeneralPreferences
import com.tom.rv2ide.projects.internal.ProjectManagerImpl
import com.tom.rv2ide.utils.Environment
import kotlinx.coroutines.runBlocking
import org.appdevforall.codeonthego.plugins.IPlugin
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.PluginLogger
import org.appdevforall.codeonthego.plugins.manager.services.IdeEditorServiceImpl
import org.appdevforall.codeonthego.plugins.manager.services.IdeUbuntuServiceImpl
import org.appdevforall.codeonthego.plugins.manager.services.UbuntuServiceHost
import org.appdevforall.codeonthego.plugins.services.IdeUbuntuService
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceState
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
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
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 插件 Ubuntu 服务（[IdeUbuntuService]）的接入与生命周期：每个插件拿到按自身权限、编辑器当前
 * 打开项目构造的实例；禁用/卸载/初始化失败关闭并停止服务，deactivate 抛异常时保持启用且服务
 * 继续可用（与 DebuggerEndpointService 相同的关闭时机）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class PluginManagerUbuntuServiceTest {
  private lateinit var project: File
  private lateinit var host: RecordingUbuntuHost
  private val templatesDir = Environment.TEMPLATES_DIR

  private class RecordingUbuntuHost : UbuntuServiceHost {
    val commands = mutableListOf<Pair<String, String>>()
    val commandDirs = mutableListOf<File>()
    val starts = mutableListOf<Pair<String, String>>()
    val stopAllCalls = mutableListOf<String>()
    val removeDataCalls = mutableListOf<String>()

    override suspend fun isUbuntuInstalled(): Boolean = true

    override suspend fun runCommand(
      pluginId: String,
      command: String,
      workingDirectory: File,
      timeoutMs: Long,
      isCancelled: () -> Boolean,
    ): UbuntuCommandResult {
      commands += pluginId to command
      commandDirs += workingDirectory
      if (isCancelled()) throw CancellationException("cancelled")
      return UbuntuCommandResult.Completed(0, "ok", "")
    }

    override suspend fun startService(
      pluginId: String,
      serviceId: String,
      command: String,
      workingDirectory: File,
      port: Int?,
      timeoutMs: Long,
      isCancelled: () -> Boolean,
    ): UbuntuServiceStartResult {
      starts += pluginId to serviceId
      if (isCancelled()) throw CancellationException("cancelled")
      return UbuntuServiceStartResult.Started(
        UbuntuServiceStatus(serviceId, UbuntuServiceState.RUNNING, pid = 7, port = port, portReady = port != null),
      )
    }

    override suspend fun stopService(
      pluginId: String,
      serviceId: String,
    ): UbuntuServiceStatus? = null

    override suspend fun status(
      pluginId: String,
      serviceId: String,
    ): UbuntuServiceStatus? = null

    override suspend fun list(pluginId: String): List<UbuntuServiceStatus> = emptyList()

    override suspend fun logs(
      pluginId: String,
      serviceId: String,
      maxLines: Int,
    ): UbuntuLogs? = null

    override fun stopAllForPlugin(pluginId: String) {
      stopAllCalls += pluginId
    }

    override fun removePluginData(pluginId: String) {
      removeDataCalls += pluginId
    }
  }

  @Before
  fun setUp() {
    project = Files.createTempDirectory("proj").toFile()
    Environment.TEMPLATES_DIR = File(RuntimeEnvironment.getApplication().filesDir, "templates").apply { mkdirs() }
    host = RecordingUbuntuHost()
    IdeUbuntuServiceImpl.setServiceHost(host)
  }

  @After
  fun tearDown() {
    IdeUbuntuServiceImpl.setServiceHost(null)
    QuietLogger.failOn = null
    forgetPluginManager()
    Environment.TEMPLATES_DIR = templatesDir
    runCatching { ProjectManagerImpl.getInstance().closeSession() }
    GeneralPreferences.lastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
    project.deleteRecursively()
  }

  private fun pluginManager() = PluginManager.getInstance(RuntimeEnvironment.getApplication(), Any(), QuietLogger)

  private fun forgetPluginManager() {
    PluginManager::class.java
      .getDeclaredField("INSTANCE")
      .apply { isAccessible = true }
      .set(null, null)
  }

  private fun openInEditor(dir: File) {
    ProjectManagerImpl.getInstance().openSession(dir)
    GeneralPreferences.lastOpenedProject = dir.absolutePath
    pluginManager().setEditorProvider(OpenEditor)
  }

  private fun load(
    id: String,
    permissions: String = "ubuntu.services,system.commands",
    mainClass: Class<out IPlugin> = ContextKeepingPlugin::class.java,
  ): IdeUbuntuService {
    val file =
      fakePlugin(
        File(RuntimeEnvironment.getApplication().filesDir, "plugins/$id.cgp"),
        id,
        permissions,
        mainClass,
      )
    val result = pluginManager().loadPlugin(file)
    assertThat(result.isSuccess).isTrue()
    val plugin = pluginManager().getPlugin(id) as ContextKeepingPlugin
    return checkNotNull(plugin.context.services.get(IdeUbuntuService::class.java)) { "no IdeUbuntuService for $id" }
  }

  private fun assertCancelled(block: suspend () -> Unit) {
    val outcome = runBlocking { runCatching { block() } }
    assertThat(outcome.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
  }

  @Test
  fun `each plugin gets a service with its own permissions and the editor project`() {
    openInEditor(project)
    val allowed = load("allowed")
    val denied = load("denied", "filesystem.read")

    val result = runBlocking { allowed.runCommand("echo ok") }
    assertThat(result).isEqualTo(UbuntuCommandResult.Completed(0, "ok", ""))
    assertThat(host.commands).containsExactly("allowed" to "echo ok")
    assertThat(host.commandDirs.single()).isEqualTo(project.canonicalFile)

    val deniedResult = runBlocking { runCatching { denied.runCommand("echo nope") } }
    assertThat(deniedResult.exceptionOrNull()).isInstanceOf(SecurityException::class.java)
    assertThat(runBlocking { denied.isUbuntuReady() }).isTrue()
  }

  @Test
  fun `current project comes from the editor not the last opened project`() {
    openInEditor(project)
    val service = load("p")
    pluginManager().setEditorProvider(null)

    val result = runBlocking { service.runCommand("ls") }

    assertThat(result).isInstanceOf(UbuntuCommandResult.Failed::class.java)
    assertThat((result as UbuntuCommandResult.Failed).reason).isEqualTo(UbuntuFailure.NO_PROJECT)
    assertThat(host.commands).isEmpty()
  }

  @Test
  fun `a disabled plugin refuses and enabling reopens it`() {
    openInEditor(project)
    val service = load("p")
    assertThat(runBlocking { service.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)

    assertThat(pluginManager().disablePlugin("p")).isTrue()
    assertCancelled { service.runCommand("ls") }
    assertThat(host.stopAllCalls).contains("p")

    assertThat(pluginManager().enablePlugin("p")).isTrue()
    assertThat(runBlocking { service.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
  }

  @Test
  fun `a disable whose deactivate throws leaves the service open`() {
    openInEditor(project)
    val service = load("p", mainClass = FailingDeactivatePlugin::class.java)

    assertThat(pluginManager().disablePlugin("p")).isFalse()

    assertThat(pluginManager().getLoadedPlugin("p")).isNotNull()
    assertThat(runBlocking { service.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
    assertThat(host.stopAllCalls).isEmpty()
  }

  @Test
  fun `force disable stops the service even when deactivate throws`() {
    openInEditor(project)
    val service = load("p", mainClass = FailingDeactivatePlugin::class.java)

    pluginManager().forceDisablePlugin("p")

    assertCancelled { service.runCommand("ls") }
    assertThat(host.stopAllCalls).contains("p")
  }

  @Test
  fun `unloading a plugin stops its services and closes the service`() {
    openInEditor(project)
    val service = load("p")

    assertThat(pluginManager().unloadPlugin("p")).isTrue()

    assertCancelled { service.runCommand("ls") }
    assertThat(host.stopAllCalls).contains("p")
  }

  @Test
  fun `an initialize that starts a service and then fails stops it`() {
    openInEditor(project)
    ServiceStartingInInitializePlugin.service = null
    val file =
      fakePlugin(
        File(RuntimeEnvironment.getApplication().filesDir, "plugins/initfail.cgp"),
        "initfail",
        "ubuntu.services,system.commands",
        ServiceStartingInInitializePlugin::class.java,
      )

    assertThat(pluginManager().loadPlugin(file).isFailure).isTrue()

    assertThat(ServiceStartingInInitializePlugin.service).isNotNull()
    assertThat(host.starts).containsExactly("initfail" to "svc")
    assertThat(host.stopAllCalls).contains("initfail")
    assertCancelled { ServiceStartingInInitializePlugin.service!!.runCommand("ls") }
  }

  @Test
  fun `a plugin that fails after initialize is left with a closed service`() {
    openInEditor(project)
    ServiceKeepingPlugin.service = null
    QuietLogger.failOn = "Registered resource context for plugin: keeper"
    val file =
      fakePlugin(
        File(RuntimeEnvironment.getApplication().filesDir, "plugins/keeper.cgp"),
        "keeper",
        "ubuntu.services,system.commands",
        ServiceKeepingPlugin::class.java,
      )

    assertThat(pluginManager().loadPlugin(file).isFailure).isTrue()

    assertThat(ServiceKeepingPlugin.service).isNotNull()
    assertThat(host.stopAllCalls).contains("keeper")
    assertCancelled { ServiceKeepingPlugin.service!!.runCommand("ls") }
  }

  @Test
  fun `a plugin saved as disabled gets a closed service until enabled`() {
    openInEditor(project)
    load("p")
    assertThat(pluginManager().disablePlugin("p")).isTrue()
    assertThat(pluginManager().unloadPlugin("p")).isTrue()

    val reloaded = load("p")

    assertCancelled { reloaded.runCommand("ls") }
    assertThat(pluginManager().enablePlugin("p")).isTrue()
    assertThat(runBlocking { reloaded.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
  }

  private fun fakePlugin(
    file: File,
    id: String,
    permissions: String,
    mainClass: Class<out IPlugin>,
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
                putString("plugin.main_class", mainClass.name)
                putString("plugin.permissions", permissions)
              }
          }
      }
    shadowOf(RuntimeEnvironment.getApplication().packageManager).setPackageArchiveInfo(file.absolutePath, info)
    return file
  }

  /** Keeps its context so the test can fetch the service it was given. */
  open class ContextKeepingPlugin : IPlugin {
    lateinit var context: PluginContext

    override fun initialize(context: PluginContext): Boolean {
      this.context = context
      return true
    }

    override fun activate() = true

    override fun deactivate() = true

    override fun dispose() = Unit
  }

  /** Starts a service in initialize(), then reports failure. */
  class ServiceStartingInInitializePlugin : ContextKeepingPlugin() {
    override fun initialize(context: PluginContext): Boolean {
      val service = checkNotNull(context.services.get(IdeUbuntuService::class.java))
      ServiceStartingInInitializePlugin.service = service
      runBlocking { service.startService("svc", "python3 -m http.server") }
      return false
    }

    companion object {
      @Volatile
      var service: IdeUbuntuService? = null
    }
  }

  /** Keeps its service where the test can reach it when a later load step fails. */
  class ServiceKeepingPlugin : ContextKeepingPlugin() {
    override fun initialize(context: PluginContext): Boolean {
      service = context.services.get(IdeUbuntuService::class.java)
      return super.initialize(context)
    }

    companion object {
      @Volatile
      var service: IdeUbuntuService? = null
    }
  }

  class FailingDeactivatePlugin : ContextKeepingPlugin() {
    override fun deactivate(): Boolean = error("deactivate failed")
  }

  private object OpenEditor : IdeEditorServiceImpl.EditorProvider {
    override fun getCurrentFile(): File? = null

    override fun getOpenFiles(): List<File> = emptyList()

    override fun isFileOpen(file: File): Boolean = false

    override fun getCurrentSelection(): String? = null
  }

  private object QuietLogger : PluginLogger {
    override val pluginId = "test"

    @Volatile
    var failOn: String? = null

    override fun debug(message: String) {
      if (failOn?.let(message::startsWith) == true) throw IllegalStateException("simulated failure at: $message")
    }

    override fun debug(
      message: String,
      error: Throwable,
    ) = Unit

    override fun info(message: String) = Unit

    override fun info(
      message: String,
      error: Throwable,
    ) = Unit

    override fun warn(message: String) = Unit

    override fun warn(
      message: String,
      error: Throwable,
    ) = Unit

    override fun error(message: String) = Unit

    override fun error(
      message: String,
      error: Throwable,
    ) = Unit
  }
}
