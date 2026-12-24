package org.appdevforall.codeonthego.plugins.manager.services

import kotlinx.coroutines.CancellationException
import org.appdevforall.codeonthego.plugins.services.UbuntuCommandResult
import org.appdevforall.codeonthego.plugins.services.UbuntuLogs
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStartResult
import org.appdevforall.codeonthego.plugins.services.UbuntuServiceStatus
import java.io.File

/**
 * Host-side Ubuntu (proot) environment behind [IdeUbuntuServiceImpl]: one-shot commands and
 * per-plugin managed services. The app module owns the container and installs one with
 * [IdeUbuntuServiceImpl.setServiceHost]; this module cannot reach the Ubuntu container itself.
 */
interface UbuntuServiceHost {
  /** True when an Ubuntu rootfs is installed and proot works on this device. */
  suspend fun isUbuntuInstalled(): Boolean

  /**
   * Runs [command] in [workingDirectory] and waits for it to exit. [isCancelled] is polled while
   * it runs; when it returns true the host terminates the process tree and throws
   * [CancellationException]. Non-zero exit codes are returned as [UbuntuCommandResult.Completed].
   */
  suspend fun runCommand(
    pluginId: String,
    command: String,
    workingDirectory: File,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuCommandResult

  /**
   * Starts service [serviceId] of [pluginId] in [workingDirectory], or returns the already
   * running service's status. When [isCancelled] becomes true before the service is ready, the
   * host terminates any process it started and throws [CancellationException].
   */
  suspend fun startService(
    pluginId: String,
    serviceId: String,
    command: String,
    workingDirectory: File,
    port: Int?,
    timeoutMs: Long,
    isCancelled: () -> Boolean,
  ): UbuntuServiceStartResult

  /** Stops [pluginId]'s service [serviceId], or returns null when that plugin has no such id. */
  suspend fun stopService(
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus?

  /** [pluginId]'s service [serviceId], or null when that plugin has no such id. */
  suspend fun status(
    pluginId: String,
    serviceId: String,
  ): UbuntuServiceStatus?

  /** All of [pluginId]'s services, including stopped and failed ones. */
  suspend fun list(pluginId: String): List<UbuntuServiceStatus>

  /** Log tail of [pluginId]'s service [serviceId], or null when that plugin has no such id. */
  suspend fun logs(
    pluginId: String,
    serviceId: String,
    maxLines: Int,
  ): UbuntuLogs?

  /**
   * Stops every service of [pluginId]. Safe to call from any thread; must not wait for process
   * teardown to finish (the host reaps terminated trees in the background).
   */
  fun stopAllForPlugin(pluginId: String)

  /** Deletes [pluginId]'s service logs after its services were stopped. Safe from any thread. */
  fun removePluginData(pluginId: String)
}
