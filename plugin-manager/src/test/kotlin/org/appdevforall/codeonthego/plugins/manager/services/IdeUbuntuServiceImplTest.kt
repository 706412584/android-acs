package org.appdevforall.codeonthego.plugins.manager.services

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceState
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class IdeUbuntuServiceImplTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var project: File

  @Before
  fun setUp() {
    project = tmp.newFolder("project")
  }

  @After
  fun tearDown() {
    IdeUbuntuServiceImpl.setServiceHost(null)
  }

  private class CommandCall(
    val pluginId: String,
    val command: String,
    val workingDirectory: File,
    val timeoutMs: Long,
    val isCancelled: () -> Boolean,
  )

  private class StartCall(
    val pluginId: String,
    val serviceId: String,
    val command: String,
    val workingDirectory: File,
    val port: Int?,
    val timeoutMs: Long,
    val isCancelled: () -> Boolean,
  )

  private class FakeHost(
    var installed: Boolean = true,
  ) : UbuntuServiceHost {
    val commands = mutableListOf<CommandCall>()
    val starts = mutableListOf<StartCall>()
    val stops = mutableListOf<Pair<String, String>>()
    val statusCalls = mutableListOf<Pair<String, String>>()
    val listCalls = mutableListOf<String>()
    val logsCalls = mutableListOf<Triple<String, String, Int>>()
    val stopAllCalls = mutableListOf<String>()
    val removeDataCalls = mutableListOf<String>()
    var runGate: CompletableDeferred<Unit>? = null
    var startCancelledAtCall: Boolean? = null
    var commandResult: UbuntuCommandResult = UbuntuCommandResult.Completed(0, "ok", "")
    var serviceStatus: UbuntuServiceStatus? = UbuntuServiceStatus("svc", UbuntuServiceState.RUNNING)
    var logsResult: UbuntuLogs? = UbuntuLogs("log")

    override suspend fun isUbuntuInstalled(): Boolean = installed

    override suspend fun runCommand(
      pluginId: String,
      command: String,
      workingDirectory: File,
      timeoutMs: Long,
      isCancelled: () -> Boolean,
    ): UbuntuCommandResult {
      commands += CommandCall(pluginId, command, workingDirectory, timeoutMs, isCancelled)
      runGate?.await()
      if (isCancelled()) throw CancellationException("cancelled")
      return commandResult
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
      starts += StartCall(pluginId, serviceId, command, workingDirectory, port, timeoutMs, isCancelled)
      startCancelledAtCall = isCancelled()
      if (isCancelled()) throw CancellationException("cancelled")
      return UbuntuServiceStartResult.Started(
        UbuntuServiceStatus(serviceId, UbuntuServiceState.RUNNING, pid = 42, port = port, portReady = port != null),
      )
    }

    override suspend fun stopService(
      pluginId: String,
      serviceId: String,
    ): UbuntuServiceStatus? {
      stops += pluginId to serviceId
      return serviceStatus
    }

    override suspend fun status(
      pluginId: String,
      serviceId: String,
    ): UbuntuServiceStatus? {
      statusCalls += pluginId to serviceId
      return serviceStatus
    }

    override suspend fun list(pluginId: String): List<UbuntuServiceStatus> {
      listCalls += pluginId
      return listOfNotNull(serviceStatus)
    }

    override suspend fun logs(
      pluginId: String,
      serviceId: String,
      maxLines: Int,
    ): UbuntuLogs? {
      logsCalls += Triple(pluginId, serviceId, maxLines)
      return logsResult
    }

    override fun stopAllForPlugin(pluginId: String) {
      stopAllCalls += pluginId
    }

    override fun removePluginData(pluginId: String) {
      removeDataCalls += pluginId
    }
  }

  private fun service(
    host: UbuntuServiceHost? = FakeHost(),
    projectRoot: File? = project,
    permissions: Set<PluginPermission> = setOf(PluginPermission.UBUNTU_SERVICES, PluginPermission.SYSTEM_COMMANDS),
    startOpen: Boolean = true,
  ) = IdeUbuntuServiceImpl(
    pluginId = "test.plugin",
    permissions = permissions,
    projectRootProvider = { projectRoot },
    startOpen = startOpen,
    hostProvider = { host },
  )

  private fun <T> await(block: suspend () -> T): T = runBlocking { withTimeout(5_000) { block() } }

  private fun assertThrowsSecurity(block: suspend () -> Unit) {
    try {
      await(block)
      throw AssertionError("expected SecurityException")
    } catch (_: SecurityException) {
      // expected
    }
  }

  private fun assertThrowsIllegalArgument(block: suspend () -> Unit) {
    try {
      await(block)
      throw AssertionError("expected IllegalArgumentException")
    } catch (_: IllegalArgumentException) {
      // expected
    }
  }

  private fun assertThrowsCancelled(block: suspend () -> Unit) {
    try {
      await(block)
      throw AssertionError("expected CancellationException")
    } catch (_: CancellationException) {
      // expected
    }
  }

  @Test
  fun readyNeedsNoPermissionAndNoHost() {
    val host = FakeHost(installed = true)
    assertThat(await { service(host = host, permissions = emptySet()).isUbuntuReady() }).isTrue()
    assertThat(await { service(host = FakeHost(installed = false), permissions = emptySet()).isUbuntuReady() }).isFalse()
    assertThat(await { service(host = null).isUbuntuReady() }).isFalse()
    assertThat(host.commands).isEmpty()
  }

  @Test
  fun runningCommandsRequiresUbuntuServicesPermission() {
    val host = FakeHost()
    assertThrowsSecurity { service(host = host, permissions = emptySet()).runCommand("ls") }
    assertThat(host.commands).isEmpty()
  }

  @Test
  fun startingAServiceRequiresBothPermissions() {
    val host = FakeHost()
    assertThrowsSecurity {
      service(host = host, permissions = setOf(PluginPermission.UBUNTU_SERVICES))
        .startService("svc", "python3 -m http.server 8080")
    }
    assertThrowsSecurity {
      service(host = host, permissions = setOf(PluginPermission.SYSTEM_COMMANDS))
        .startService("svc", "python3 -m http.server 8080")
    }
    assertThat(host.starts).isEmpty()
  }

  @Test
  fun managingServicesRequiresUbuntuServicesPermission() {
    val host = FakeHost()
    val denied = service(host = host, permissions = emptySet())
    assertThrowsSecurity { denied.stopService("svc") }
    assertThrowsSecurity { denied.status("svc") }
    assertThrowsSecurity { denied.list() }
    assertThrowsSecurity { denied.logs("svc") }
    assertThat(host.stops).isEmpty()
    assertThat(host.statusCalls).isEmpty()
    assertThat(host.listCalls).isEmpty()
    assertThat(host.logsCalls).isEmpty()
  }

  @Test
  fun noProjectIsReportedWithoutAskingTheHost() {
    val host = FakeHost()
    val service = service(host = host, projectRoot = null)

    assertThat(await { service.runCommand("ls", workingDirectory = "sub") })
      .isEqualTo(UbuntuCommandResult.Failed(UbuntuFailure.NO_PROJECT, "No project is open"))
    assertThat(await { service.startService("svc", "ls", workingDirectory = "sub") })
      .isEqualTo(UbuntuServiceStartResult.Failed(UbuntuFailure.NO_PROJECT, "No project is open"))
    assertThat(host.commands).isEmpty()
    assertThat(host.starts).isEmpty()
  }

  @Test
  fun missingWorkingDirectoryDoesNotStart() {
    val host = FakeHost()
    val result = await { service(host = host).runCommand("ls", workingDirectory = "nope") }

    assertThat(result).isInstanceOf(UbuntuCommandResult.Failed::class.java)
    assertThat((result as UbuntuCommandResult.Failed).reason).isEqualTo(UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND)
    val start = await { service(host = host).startService("svc", "ls", workingDirectory = "nope") }
    assertThat(start).isInstanceOf(UbuntuServiceStartResult.Failed::class.java)
    assertThat((start as UbuntuServiceStartResult.Failed).reason).isEqualTo(UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND)
    assertThat(host.commands).isEmpty()
    assertThat(host.starts).isEmpty()
  }

  @Test
  fun workingDirectoryOutsideTheProjectIsRejected() {
    val outside = tmp.newFolder("outside")
    val host = FakeHost()
    assertThrowsSecurity { service(host = host).runCommand("ls", workingDirectory = outside.absolutePath) }
    assertThrowsSecurity { service(host = host).startService("svc", "ls", workingDirectory = "../outside") }
    assertThat(host.commands).isEmpty()
    assertThat(host.starts).isEmpty()
  }

  @Test
  fun workingDirectoryDefaultsToTheProjectRootAndIsCanonical() {
    val host = FakeHost()
    await { service(host = host).runCommand("ls") }
    assertThat(host.commands.single().workingDirectory).isEqualTo(project.canonicalFile)

    val sub = tmp.newFolder("project", "app")
    await { service(host = host).runCommand("ls", workingDirectory = "app") }
    assertThat(host.commands.last().workingDirectory).isEqualTo(sub.canonicalFile)
  }

  @Test
  fun hostMissingFollowsTheUnavailableConvention() {
    val service = service(host = null)

    assertThat(await { service.isUbuntuReady() }).isFalse()
    assertThat(await { service.runCommand("ls") })
      .isEqualTo(UbuntuCommandResult.Failed(UbuntuFailure.HOST_UNAVAILABLE, "The Ubuntu service is not available"))
    assertThat(await { service.startService("svc", "ls") })
      .isEqualTo(UbuntuServiceStartResult.Failed(UbuntuFailure.HOST_UNAVAILABLE, "The Ubuntu service is not available"))
    assertThat(await { service.stopService("svc") }).isNull()
    assertThat(await { service.status("svc") }).isNull()
    assertThat(await { service.list() }).isEmpty()
    assertThat(await { service.logs("svc") }).isNull()
  }

  @Test
  fun ubuntuNotInstalledIsReportedByRunAndStart() {
    val host = FakeHost(installed = false)
    val service = service(host = host)

    assertThat(await { service.runCommand("ls") })
      .isEqualTo(UbuntuCommandResult.Failed(UbuntuFailure.UBUNTU_NOT_INSTALLED, "Ubuntu is not installed"))
    assertThat(await { service.startService("svc", "ls") })
      .isEqualTo(UbuntuServiceStartResult.Failed(UbuntuFailure.UBUNTU_NOT_INSTALLED, "Ubuntu is not installed"))
    assertThat(host.commands).isEmpty()
    assertThat(host.starts).isEmpty()
  }

  @Test
  fun invalidArgumentsAreRejected() {
    val service = service()
    assertThrowsIllegalArgument { service.runCommand("   ") }
    assertThrowsIllegalArgument { service.runCommand("x".repeat(16 * 1024 + 1)) }
    assertThrowsIllegalArgument { service.runCommand("ls", timeoutMs = 999) }
    assertThrowsIllegalArgument { service.runCommand("ls", timeoutMs = 600_001) }
    assertThrowsIllegalArgument { service.startService("-bad", "ls") }
    assertThrowsIllegalArgument { service.startService("x".repeat(33), "ls") }
    assertThrowsIllegalArgument { service.startService("svc", "") }
    assertThrowsIllegalArgument { service.startService("svc", "x".repeat(4 * 1024 + 1)) }
    assertThrowsIllegalArgument { service.startService("svc", "ls", port = 0) }
    assertThrowsIllegalArgument { service.startService("svc", "ls", port = 65536) }
    assertThrowsIllegalArgument { service.startService("svc", "ls", timeoutMs = 30_001) }
  }

  @Test
  fun aClosedServiceRefusesUntilReopened() {
    val host = FakeHost()
    val service = service(host = host, startOpen = false)

    assertThat(await { service.isUbuntuReady() }).isTrue()
    assertThrowsCancelled { service.runCommand("ls") }
    assertThrowsCancelled { service.startService("svc", "ls") }
    assertThrowsCancelled { service.stopService("svc") }
    assertThrowsCancelled { service.status("svc") }
    assertThrowsCancelled { service.list() }
    assertThrowsCancelled { service.logs("svc") }
    assertThat(host.commands).isEmpty()

    service.reopen()
    assertThat(await { service.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
  }

  @Test
  fun cancelAllStopsServicesCancelsWaitingCallsAndCloses() {
    val host = FakeHost().apply { runGate = CompletableDeferred() }
    val service = service(host = host)

    runBlocking {
      val run = async { service.runCommand("sleep 100") }
      while (host.commands.isEmpty()) yield()
      service.cancelAll()
      withTimeout(5_000) { run.join() }
      assertThat(run.isCancelled).isTrue()
    }

    assertThat(host.stopAllCalls).contains("test.plugin")
    assertThat(host.commands.single().isCancelled()).isTrue()
    assertThrowsCancelled { service.runCommand("ls") }

    service.reopen()
    host.runGate = null
    assertThat(await { service.runCommand("ls") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
  }

  @Test
  fun commandConcurrencyIsCappedPerPlugin() {
    val host = FakeHost().apply { runGate = CompletableDeferred() }
    val service = service(host = host)

    runBlocking {
      val first = async { service.runCommand("one") }
      val second = async { service.runCommand("two") }
      while (host.commands.size < 2) yield()
      val third = service.runCommand("three")
      assertThat(third).isInstanceOf(UbuntuCommandResult.Failed::class.java)
      assertThat((third as UbuntuCommandResult.Failed).reason).isEqualTo(UbuntuFailure.CONCURRENCY_LIMIT)
      host.runGate!!.complete(Unit)
      withTimeout(5_000) {
        first.await()
        second.await()
      }
    }
    assertThat(host.commands).hasSize(2)

    host.runGate = null
    assertThat(await { service.runCommand("four") }).isInstanceOf(UbuntuCommandResult.Completed::class.java)
  }

  @Test
  fun startServiceDelegatesArgumentsAndReturnsTheHostResult() {
    val host = FakeHost()
    val sub = tmp.newFolder("project", "server")
    val result =
      await {
        service(host = host).startService("http", "python3 -m http.server 8080 --bind 127.0.0.1", "server", 8080, 5_000)
      }

    val call = host.starts.single()
    assertThat(call.pluginId).isEqualTo("test.plugin")
    assertThat(call.serviceId).isEqualTo("http")
    assertThat(call.command).isEqualTo("python3 -m http.server 8080 --bind 127.0.0.1")
    assertThat(call.workingDirectory).isEqualTo(sub.canonicalFile)
    assertThat(call.port).isEqualTo(8080)
    assertThat(call.timeoutMs).isEqualTo(5_000)
    assertThat(host.startCancelledAtCall).isFalse()
    assertThat(result).isInstanceOf(UbuntuServiceStartResult.Started::class.java)
    val status = (result as UbuntuServiceStartResult.Started).status
    assertThat(status.id).isEqualTo("http")
    assertThat(status.state).isEqualTo(UbuntuServiceState.RUNNING)
    assertThat(status.port).isEqualTo(8080)
    assertThat(status.portReady).isTrue()
  }

  @Test
  fun serviceCallsDelegateAndLogsAreClamped() {
    val host = FakeHost()
    val service = service(host = host)

    assertThat(await { service.stopService("svc") }).isEqualTo(host.serviceStatus)
    assertThat(await { service.status("svc") }).isEqualTo(host.serviceStatus)
    assertThat(await { service.list() }).containsExactly(host.serviceStatus)
    assertThat(await { service.logs("svc", 0) }).isEqualTo(host.logsResult)
    assertThat(await { service.logs("svc", 9999) }).isEqualTo(host.logsResult)

    assertThat(host.stops).containsExactly("test.plugin" to "svc")
    assertThat(host.statusCalls).containsExactly("test.plugin" to "svc")
    assertThat(host.listCalls).containsExactly("test.plugin")
    assertThat(host.logsCalls.map { it.third }).containsExactly(1, 500).inOrder()
  }

  @Test
  fun removePluginDataForwardsToTheInstalledHost() {
    val host = FakeHost()
    IdeUbuntuServiceImpl.setServiceHost(host)

    IdeUbuntuServiceImpl.removePluginData("test.plugin")

    assertThat(host.removeDataCalls).containsExactly("test.plugin")
  }
}
