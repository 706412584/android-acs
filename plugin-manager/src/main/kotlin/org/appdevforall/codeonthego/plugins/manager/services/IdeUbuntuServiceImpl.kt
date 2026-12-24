package org.appdevforall.codeonthego.plugins.manager.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.services.IdeUbuntuService
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuFailure
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.InvalidPathException
import java.util.Collections
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The [IdeUbuntuService] the plugin manager registers for each plugin, with that plugin's
 * permissions. It validates calls and runs their I/O off the caller's thread; the Ubuntu
 * container and the per-plugin service table live in the app module, behind [UbuntuServiceHost].
 *
 * A plugin's service is open while the plugin is enabled. [cancelAll] closes it, cancels waiting
 * calls and asks the host to stop the plugin's services (when it is disabled or unloaded);
 * [reopen] opens it again on enable. Like [DebuggerEndpointServiceImpl], permissions are copied so
 * changing the source set grants nothing.
 */
class IdeUbuntuServiceImpl(
  private val pluginId: String,
  permissions: Set<PluginPermission>,
  private val projectRootProvider: () -> File?,
  /** False for a plugin saved as disabled: it stays closed through its own initialize() until [reopen]. */
  startOpen: Boolean = true,
  private val hostProvider: () -> UbuntuServiceHost? = { serviceHost },
) : IdeUbuntuService {
  private val permissions: Set<PluginPermission> =
    Collections.unmodifiableSet(EnumSet.noneOf(PluginPermission::class.java).apply { addAll(permissions) })

  private val activeCommands = AtomicInteger(0)
  private val waiting = ConcurrentHashMap.newKeySet<Job>()

  // Set by cancelAll, cleared by reopen. A disabled or unloaded plugin keeps its services, and
  // any coroutine it left running, so every entry point checks this again after it suspends.
  @Volatile
  private var closed = !startOpen

  override suspend fun isUbuntuReady(): Boolean {
    val host = hostProvider() ?: return false
    return isInstalled(host)
  }

  override suspend fun runCommand(
    command: String,
    workingDirectory: String?,
    timeoutMs: Long,
  ): UbuntuCommandResult {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    validateCommand(command, MAX_COMMAND_CHARS, "command")
    validateRange(timeoutMs, MIN_COMMAND_TIMEOUT_MS, MAX_COMMAND_TIMEOUT_MS, "timeoutMs")
    requireOpen()

    val host =
      hostProvider()
        ?: return UbuntuCommandResult.Failed(UbuntuFailure.HOST_UNAVAILABLE, HOST_UNAVAILABLE_MESSAGE)
    if (!isInstalled(host)) {
      return UbuntuCommandResult.Failed(UbuntuFailure.UBUNTU_NOT_INSTALLED, UBUNTU_NOT_INSTALLED_MESSAGE)
    }
    val directory =
      when (val resolved = resolveDirectory(workingDirectory)) {
        is DirectoryResult.Ok -> resolved.dir
        is DirectoryResult.Failed -> return UbuntuCommandResult.Failed(resolved.reason, resolved.message)
      }

    if (activeCommands.incrementAndGet() > MAX_CONCURRENT_COMMANDS) {
      activeCommands.decrementAndGet()
      return UbuntuCommandResult.Failed(
        UbuntuFailure.CONCURRENCY_LIMIT,
        "Plugin already has $MAX_CONCURRENT_COMMANDS commands running",
      )
    }
    try {
      // Its own scope, so cancelAll cancels this wait and not the rest of the caller.
      return coroutineScope {
        val wait = coroutineContext.job
        waiting += wait
        try {
          if (closed) throw CancellationException(UNLOADED_MESSAGE)
          val result =
            try {
              host.runCommand(
                pluginId = pluginId,
                command = command,
                workingDirectory = directory,
                timeoutMs = timeoutMs,
                isCancelled = { closed || !wait.isActive },
              )
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              return@coroutineScope UbuntuCommandResult.Failed(
                UbuntuFailure.COMMAND_FAILED,
                e.message ?: e.javaClass.simpleName,
              )
            }
          // cancelAll may have run while the host was returning: never hand a result to a closed plugin.
          if (closed) throw CancellationException(UNLOADED_MESSAGE)
          result
        } finally {
          waiting -= wait
        }
      }
    } finally {
      activeCommands.decrementAndGet()
    }
  }

  override suspend fun startService(
    id: String,
    command: String,
    workingDirectory: String?,
    port: Int?,
    timeoutMs: Long,
  ): UbuntuServiceStartResult {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    requirePermission(PluginPermission.SYSTEM_COMMANDS)
    validateServiceId(id)
    validateCommand(command, MAX_SERVICE_COMMAND_CHARS, "command")
    if (port != null) require(port in 1..65535) { "port must be in 1..65535" }
    validateRange(timeoutMs, MIN_START_TIMEOUT_MS, MAX_START_TIMEOUT_MS, "timeoutMs")
    requireOpen()

    val host =
      hostProvider()
        ?: return UbuntuServiceStartResult.Failed(UbuntuFailure.HOST_UNAVAILABLE, HOST_UNAVAILABLE_MESSAGE)
    if (!isInstalled(host)) {
      return UbuntuServiceStartResult.Failed(UbuntuFailure.UBUNTU_NOT_INSTALLED, UBUNTU_NOT_INSTALLED_MESSAGE)
    }
    val directory =
      when (val resolved = resolveDirectory(workingDirectory)) {
        is DirectoryResult.Ok -> resolved.dir
        is DirectoryResult.Failed -> return UbuntuServiceStartResult.Failed(resolved.reason, resolved.message)
      }

    return coroutineScope {
      val wait = coroutineContext.job
      waiting += wait
      try {
        if (closed) throw CancellationException(UNLOADED_MESSAGE)
        val result =
          try {
            host.startService(
              pluginId = pluginId,
              serviceId = id,
              command = command,
              workingDirectory = directory,
              port = port,
              timeoutMs = timeoutMs,
              isCancelled = { closed || !wait.isActive },
            )
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            return@coroutineScope UbuntuServiceStartResult.Failed(
              UbuntuFailure.SERVICE_START_FAILED,
              e.message ?: e.javaClass.simpleName,
            )
          }
        if (closed) throw CancellationException(UNLOADED_MESSAGE)
        result
      } finally {
        waiting -= wait
      }
    }
  }

  override suspend fun stopService(id: String): UbuntuServiceStatus? {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    validateServiceId(id)
    requireOpen()
    val host = hostProvider() ?: return null
    return try {
      withContext(Dispatchers.IO) { host.stopService(pluginId, id) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.warn("Stopping Ubuntu service {} of plugin {} failed", id, pluginId, e)
      null
    }
  }

  override suspend fun status(id: String): UbuntuServiceStatus? {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    validateServiceId(id)
    requireOpen()
    val host = hostProvider() ?: return null
    return try {
      withContext(Dispatchers.IO) { host.status(pluginId, id) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.warn("Reading Ubuntu service {} of plugin {} failed", id, pluginId, e)
      null
    }
  }

  override suspend fun list(): List<UbuntuServiceStatus> {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    requireOpen()
    val host = hostProvider() ?: return emptyList()
    return try {
      withContext(Dispatchers.IO) { host.list(pluginId) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.warn("Listing Ubuntu services of plugin {} failed", pluginId, e)
      emptyList()
    }
  }

  override suspend fun logs(
    id: String,
    maxLines: Int,
  ): UbuntuLogs? {
    requirePermission(PluginPermission.UBUNTU_SERVICES)
    validateServiceId(id)
    requireOpen()
    val host = hostProvider() ?: return null
    val limit = maxLines.coerceIn(1, MAX_LOG_LINES)
    return try {
      withContext(Dispatchers.IO) { host.logs(pluginId, id, limit) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.warn("Reading Ubuntu service {} log of plugin {} failed", id, pluginId, e)
      null
    }
  }

  /** Refuses every later call until [reopen], as [DebuggerEndpointServiceImpl.close] does. */
  fun cancelAll() {
    closed = true
    waiting.forEach { it.cancel() }
    runCatching { hostProvider()?.stopAllForPlugin(pluginId) }
      .onFailure { log.warn("Stopping Ubuntu services of plugin {} failed", pluginId, it) }
  }

  /** Lets calls through again after [cancelAll]. Called when the plugin is enabled. */
  fun reopen() {
    closed = false
  }

  private fun requirePermission(permission: PluginPermission) {
    if (permission !in permissions) {
      throw SecurityException("Plugin $pluginId does not have ${permission.name} permission")
    }
  }

  private fun requireOpen() {
    if (closed) throw CancellationException(UNLOADED_MESSAGE)
  }

  private fun validateServiceId(id: String) {
    require(SERVICE_ID_PATTERN.matches(id)) { "id must match ${SERVICE_ID_PATTERN.pattern}" }
  }

  private fun validateCommand(
    command: String,
    maxChars: Int,
    name: String,
  ) {
    require(command.isNotBlank()) { "$name must not be blank" }
    require(command.length <= maxChars) { "$name is longer than $maxChars characters" }
  }

  private fun validateRange(
    value: Long,
    min: Long,
    max: Long,
    name: String,
  ) {
    require(value in min..max) { "$name must be in $min..$max" }
  }

  private suspend fun isInstalled(host: UbuntuServiceHost): Boolean =
    try {
      withContext(Dispatchers.IO) { host.isUbuntuInstalled() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.warn("Checking Ubuntu availability for plugin {} failed", pluginId, e)
      false
    }

  private suspend fun resolveDirectory(workingDirectory: String?): DirectoryResult =
    withContext(Dispatchers.IO) {
      val root =
        projectRootProvider()
          ?: return@withContext DirectoryResult.Failed(UbuntuFailure.NO_PROJECT, NO_PROJECT_MESSAGE)
      val resolved =
        try {
          resolvePluginWorkingDirectory(pluginId, root, workingDirectory)
        } catch (e: InvalidPathException) {
          return@withContext DirectoryResult.Failed(
            UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND,
            "Invalid working directory: ${e.message}",
          )
        }
      val dir =
        (resolved ?: root).let { candidate ->
          try {
            candidate.canonicalFile
          } catch (_: Exception) {
            candidate
          }
        }
      if (!dir.isDirectory) {
        DirectoryResult.Failed(
          UbuntuFailure.WORKING_DIRECTORY_NOT_FOUND,
          "Working directory does not exist: $dir",
        )
      } else {
        DirectoryResult.Ok(dir)
      }
    }

  private sealed class DirectoryResult {
    data class Ok(
      val dir: File,
    ) : DirectoryResult()

    data class Failed(
      val reason: UbuntuFailure,
      val message: String,
    ) : DirectoryResult()
  }

  companion object {
    private val log = LoggerFactory.getLogger(IdeUbuntuServiceImpl::class.java)

    private val SERVICE_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")

    private const val MAX_COMMAND_CHARS = 16 * 1024
    private const val MAX_SERVICE_COMMAND_CHARS = 4 * 1024
    private const val MIN_COMMAND_TIMEOUT_MS = 1_000L
    private const val MAX_COMMAND_TIMEOUT_MS = 600_000L
    private const val MIN_START_TIMEOUT_MS = 1_000L
    private const val MAX_START_TIMEOUT_MS = 30_000L
    private const val MAX_CONCURRENT_COMMANDS = 2
    private const val MAX_LOG_LINES = 500

    private const val UNLOADED_MESSAGE = "Plugin is disabled or unloaded"
    private const val HOST_UNAVAILABLE_MESSAGE = "The Ubuntu service is not available"
    private const val UBUNTU_NOT_INSTALLED_MESSAGE = "Ubuntu is not installed"
    private const val NO_PROJECT_MESSAGE = "No project is open"

    @Volatile private var serviceHost: UbuntuServiceHost? = null

    /** Set by the app module during initialization. */
    @JvmStatic
    fun setServiceHost(host: UbuntuServiceHost?) {
      serviceHost = host
    }

    /** Deletes [pluginId]'s service logs on uninstall, after its services were stopped. */
    @JvmStatic
    fun removePluginData(pluginId: String) {
      runCatching { serviceHost?.removePluginData(pluginId) }
        .onFailure { log.warn("Deleting Ubuntu service data of plugin {} failed", pluginId, it) }
    }
  }
}
