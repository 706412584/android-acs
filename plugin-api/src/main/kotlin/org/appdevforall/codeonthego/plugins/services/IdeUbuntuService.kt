package org.appdevforall.codeonthego.plugins.services

/**
 * Service interface for the IDE's Ubuntu (proot) environment: one-shot shell commands and managed
 * long-running services such as a local development server.
 *
 * Services and their ids are private to the calling plugin. The IDE stops a plugin's services and
 * cancels its running commands when the plugin is disabled or unloaded. Services are not saved and
 * do not restart by themselves: they live only while the IDE process lives and the plugin stays
 * enabled. All methods except [isUbuntuReady] throw [kotlinx.coroutines.CancellationException] while
 * the plugin is disabled or unloaded.
 *
 * Requires the UBUNTU_SERVICES permission; [startService] also requires SYSTEM_COMMANDS.
 */
interface IdeUbuntuService {
  /**
   * True when the IDE has an installed Ubuntu (proot) rootfs that can run commands. This only
   * checks availability; it starts no process. Needs no permission.
   */
  suspend fun isUbuntuReady(): Boolean

  /**
   * Runs one shell command inside the Ubuntu environment and waits for it to exit.
   *
   * The command runs with `/bin/bash -lc` in [workingDirectory]: null means the project root, a
   * relative path is resolved against the project root, and the directory must stay inside it.
   * A project must be open. A non-zero exit code is reported as [UbuntuCommandResult.Completed],
   * not as an error; stdout and stderr are UTF-8 and each is capped (see the `*Truncated` flags).
   *
   * Cancelling the calling coroutine, disabling or unloading the plugin terminates the command's
   * process tree.
   *
   * Requires the UBUNTU_SERVICES permission.
   *
   * @throws SecurityException if the permission is missing, or [workingDirectory] lies outside
   *   the project root.
   * @throws IllegalArgumentException if [command] is blank or longer than 16 KiB, or [timeoutMs]
   *   is outside 1,000..600,000 ms.
   * @throws kotlinx.coroutines.CancellationException if the caller is cancelled, or the plugin is
   *   disabled or unloaded.
   */
  suspend fun runCommand(
    command: String,
    workingDirectory: String? = null,
    timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
  ): UbuntuCommandResult

  /**
   * Starts a managed long-running service in the Ubuntu environment.
   *
   * [id] is private to this plugin and only needs to be unique among its own services; it must
   * match `[A-Za-z0-9][A-Za-z0-9._-]{0,31}`. Starting an id that is already STARTING or RUNNING
   * returns its status without replacing it; stop it first to change the command, working
   * directory or port.
   *
   * The service runs in [workingDirectory] (null means the project root; the directory must stay
   * inside the project root, and a project must be open). It is not saved and does not restart by
   * itself; it is stopped when the plugin is disabled, unloaded or uninstalled, or when the IDE
   * process dies. When [port] is non-null the IDE checks that `127.0.0.1:<port>` is free before
   * starting and waits up to [timeoutMs] for it to accept connections; a live process whose port
   * did not become ready is reported as RUNNING with [UbuntuServiceStatus.portReady] false. The
   * IDE cannot force the command to listen on loopback only: bind it to `127.0.0.1` in the
   * command (for example `--bind 127.0.0.1`).
   *
   * Requires the UBUNTU_SERVICES and SYSTEM_COMMANDS permissions.
   *
   * @throws SecurityException if a permission is missing, or [workingDirectory] lies outside
   *   the project root.
   * @throws IllegalArgumentException if [id], [command], [port] or [timeoutMs] is invalid.
   * @throws kotlinx.coroutines.CancellationException if the caller is cancelled, or the plugin is
   *   disabled or unloaded.
   */
  suspend fun startService(
    id: String,
    command: String,
    workingDirectory: String? = null,
    port: Int? = null,
    timeoutMs: Long = DEFAULT_START_TIMEOUT_MS,
  ): UbuntuServiceStartResult

  /**
   * Stops this plugin's service [id], terminating its process tree, and returns its final
   * status, or null when this plugin has no service with that id.
   *
   * Requires the UBUNTU_SERVICES permission.
   */
  suspend fun stopService(id: String): UbuntuServiceStatus?

  /**
   * The state of this plugin's service [id], or null when this plugin has no service with that
   * id. Refreshes the state of a process that exited on its own.
   *
   * Requires the UBUNTU_SERVICES permission.
   */
  suspend fun status(id: String): UbuntuServiceStatus?

  /**
   * This plugin's services known in the current IDE process, including stopped and failed ones.
   *
   * Requires the UBUNTU_SERVICES permission.
   */
  suspend fun list(): List<UbuntuServiceStatus>

  /**
   * Reads the last [maxLines] lines of this plugin's service [id] log (clamped to 1..500).
   * Returns null when this plugin has no service with that id. The text keeps the tail if it
   * exceeds 64 KiB and then sets [UbuntuLogs.truncated]. Poll this method for updates; logs are
   * not a stream. Logs of a stopped service stay readable until the plugin is uninstalled.
   *
   * Requires the UBUNTU_SERVICES permission.
   */
  suspend fun logs(
    id: String,
    maxLines: Int = DEFAULT_LOG_LINES,
  ): UbuntuLogs?

  companion object {
    const val DEFAULT_COMMAND_TIMEOUT_MS: Long = 60_000L
    const val DEFAULT_START_TIMEOUT_MS: Long = 12_000L
    const val DEFAULT_LOG_LINES: Int = 200
  }
}

/** Outcome of [IdeUbuntuService.runCommand]. */
sealed class UbuntuCommandResult {
  /**
   * The command ran and exited with [exitCode]. [stdout] and [stderr] hold up to 64 KiB each
   * (the tail when cut); their `Truncated` flags say whether some output was dropped.
   */
  data class Completed(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val stdoutTruncated: Boolean = false,
    val stderrTruncated: Boolean = false,
  ) : UbuntuCommandResult()

  /** The command was still running after [timeoutMs] and was stopped; includes its output so far. */
  data class TimedOut(
    val timeoutMs: Long,
    val stdout: String,
    val stderr: String,
    val stdoutTruncated: Boolean = false,
    val stderrTruncated: Boolean = false,
  ) : UbuntuCommandResult()

  /** The command did not run or could not be started; [message] says why. */
  data class Failed(
    val reason: UbuntuFailure,
    val message: String,
  ) : UbuntuCommandResult()
}

/** Outcome of [IdeUbuntuService.startService]. */
sealed class UbuntuServiceStartResult {
  /** The service is running (or already was); [status] is its current state. */
  data class Started(
    val status: UbuntuServiceStatus,
  ) : UbuntuServiceStartResult()

  /**
   * The service did not start. [reason] says why; [status] is the failed service's state when
   * the host managed to record one (for example its last error and log path).
   */
  data class Failed(
    val reason: UbuntuFailure,
    val message: String,
    val status: UbuntuServiceStatus? = null,
  ) : UbuntuServiceStartResult()
}

enum class UbuntuServiceState {
  STOPPED,
  STARTING,
  RUNNING,
  FAILED,
}

/**
 * State of one of a plugin's services.
 *
 * [pid] is the host-side process id, for diagnostics only. [portReady] is null when no port was
 * given or the service is not running; false means the process is alive but the port did not
 * accept connections within the start timeout.
 */
data class UbuntuServiceStatus(
  val id: String,
  val state: UbuntuServiceState,
  val pid: Int? = null,
  val port: Int? = null,
  val portReady: Boolean? = null,
  val lastError: String? = null,
)

/** Tail of a service log; [truncated] is true when only the last 64 KiB of the tail is included. */
data class UbuntuLogs(
  val text: String,
  val truncated: Boolean = false,
)

/** Why an [IdeUbuntuService] call could not complete. */
enum class UbuntuFailure {
  /** The IDE has no Ubuntu host bridge available in this process. */
  HOST_UNAVAILABLE,

  /** No Ubuntu (proot) rootfs is installed, or proot is missing for this device's ABI. */
  UBUNTU_NOT_INSTALLED,

  /** No project is open in the editor. */
  NO_PROJECT,

  /** The requested working directory does not exist or is not a directory. */
  WORKING_DIRECTORY_NOT_FOUND,

  /** This plugin already has the maximum number of commands running. */
  CONCURRENCY_LIMIT,

  /** This plugin or the IDE already has the maximum number of services running. */
  SERVICE_LIMIT,

  /** The service exited early, its port was busy, or its process could not be started. */
  SERVICE_START_FAILED,

  /** The command could not be started. */
  COMMAND_FAILED,
}
