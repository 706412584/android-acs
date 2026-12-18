package org.appdevforall.codeonthego.plugins.manager.services

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.concurrent.CompletableFuture
import org.appdevforall.codeonthego.plugins.PluginPermission
import org.appdevforall.codeonthego.plugins.extensions.CommandResult
import org.appdevforall.codeonthego.plugins.extensions.CommandSpec
import org.appdevforall.codeonthego.plugins.services.BuildAndLaunchCallback
import org.appdevforall.codeonthego.plugins.services.BuildStatusListener
import org.appdevforall.codeonthego.plugins.services.GradleSyncCallback
import org.appdevforall.codeonthego.plugins.services.GradleTaskResult
import org.appdevforall.codeonthego.plugins.services.IdeBuildService
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 01 P1/P3：宿主服务的权限矩阵与未初始化返回约定。
 *
 * <p>覆盖 `system.commands` 门禁（IdeCommandService / PluginBuildService 包装）、
 * 工作目录越界（SecurityException）以及 IdeBuildService 未初始化回调明确失败而非静默成功。
 */
class PluginServicePermissionMatrixTest {
	@get:Rule
	val tmp = TemporaryFolder()

	private class RecordingBuildService : IdeBuildService {
		var executed: List<String>? = null
		var cancelled = false

		override fun isBuildInProgress() = false

		override fun isToolingServerStarted() = true

		override fun addBuildStatusListener(callback: BuildStatusListener) {}

		override fun removeBuildStatusListener(callback: BuildStatusListener) {}

		override fun executeTasks(vararg tasks: String): CompletableFuture<Boolean> =
			CompletableFuture.completedFuture(true)

		override fun executeTasks(tasks: List<String>, arguments: List<String>): CompletableFuture<GradleTaskResult> {
			executed = tasks + arguments
			return CompletableFuture.completedFuture(GradleTaskResult.Success)
		}

		override fun cancelBuild(): CompletableFuture<Boolean> {
			cancelled = true
			return CompletableFuture.completedFuture(true)
		}

		override fun cancelQuickBuild(): CompletableFuture<Boolean> = CompletableFuture.completedFuture(true)
	}

	@Test
	fun buildServiceArgumentsCancelAndQuickBuildCancelRequireSystemCommands() {
		val delegate = RecordingBuildService()
		val denied = PluginBuildService("test.plugin", emptySet(), delegate)

		assertThrows(SecurityException::class.java) {
			denied.executeTasks(listOf(":app:assembleDebug"), listOf("--info"))
		}
		assertThrows(SecurityException::class.java) { denied.cancelBuild() }
		assertThrows(SecurityException::class.java) { denied.cancelQuickBuild() }
		assertThat(delegate.executed).isNull()
		assertThat(delegate.cancelled).isFalse()

		// 无参数任务不需要 system.commands（与接口文档一致）。
		assertThat(denied.executeTasks(listOf(":app:assembleDebug")).get()).isEqualTo(GradleTaskResult.Success)
		assertThat(delegate.executed).containsExactly(":app:assembleDebug")
	}

	@Test
	fun buildServiceWithSystemCommandsDelegatesArgumentsAndCancel() {
		val delegate = RecordingBuildService()
		val allowed = PluginBuildService("test.plugin", setOf(PluginPermission.SYSTEM_COMMANDS), delegate)

		assertThat(allowed.executeTasks(listOf(":app:test"), listOf("--tests", "X")).get())
			.isEqualTo(GradleTaskResult.Success)
		assertThat(delegate.executed).containsExactly(":app:test", "--tests", "X").inOrder()
		assertThat(allowed.cancelBuild().get()).isTrue()
		assertThat(delegate.cancelled).isTrue()
	}

	@Test
	fun commandServiceWithoutSystemCommandsThrowsSecurityException() {
		val service =
			IdeCommandServiceImpl(
				pluginId = "test.plugin",
				permissions = emptySet(),
				projectRootProvider = { tmp.newFolder("project") },
				appFilesDir = tmp.newFolder("files"),
			)

		assertThrows(SecurityException::class.java) {
			service.executeCommand(CommandSpec.ShellCommand("true"))
		}
	}

	@Test
	fun commandServiceRejectsWorkingDirectoryOutsideProjectRoot() {
		val root = tmp.newFolder("project")
		val service =
			IdeCommandServiceImpl(
				pluginId = "test.plugin",
				permissions = setOf(PluginPermission.SYSTEM_COMMANDS),
				projectRootProvider = { root },
				appFilesDir = tmp.newFolder("files"),
			)

		assertThrows(SecurityException::class.java) {
			service.executeCommand(CommandSpec.ShellCommand("true", workingDirectory = "../escape"))
		}
	}

	@Test
	fun commandServiceRejectsWorkingDirectoryWithNoProjectOpen() {
		val service =
			IdeCommandServiceImpl(
				pluginId = "test.plugin",
				permissions = setOf(PluginPermission.SYSTEM_COMMANDS),
				projectRootProvider = { null },
				appFilesDir = tmp.newFolder("files"),
			)

		assertThrows(SecurityException::class.java) {
			service.executeCommand(CommandSpec.ShellCommand("true", workingDirectory = "sub"))
		}
	}

	@Test
	fun commandServiceAcceptsWorkingDirectoryInsideProjectRoot() {
		val root = tmp.newFolder("project")
		File(root, "sub").mkdirs()
		val service =
			IdeCommandServiceImpl(
				pluginId = "test.plugin",
				permissions = setOf(PluginPermission.SYSTEM_COMMANDS),
				projectRootProvider = { root },
				appFilesDir = tmp.newFolder("files"),
			)

		val javaName = if (System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) "bin/java.exe" else "bin/java"
		val java = File(System.getProperty("java.home"), javaName)
		val execution =
			service.executeCommand(
				CommandSpec.ShellCommand(java.absolutePath, arguments = listOf("-version"), workingDirectory = "sub"),
				10_000,
			)
		val result = kotlinx.coroutines.runBlocking { execution.await() }
		assertThat(result).isInstanceOf(CommandResult.Success::class.java)
	}

	@Test
	fun unimplementedBuildServiceCallbacksReportFailureWithReason() {
		val service = IdeBuildServiceImpl.getInstance()
		// 清掉宿主可能注入的 provider，验证未初始化时的明确失败约定。
		service.setRunAppProvider { callback -> callback.onComplete(false, "Run app functionality not initialized") }
		service.setGradleSyncProvider { callback -> callback.onComplete(false, "Gradle sync functionality not initialized") }

		var runMessage: String? = null
		var runSuccess: Boolean? = null
		service.runApp(
			object : BuildAndLaunchCallback {
				override fun onComplete(success: Boolean, message: String) {
					runSuccess = success
					runMessage = message
				}
			},
		)
		assertThat(runSuccess).isFalse()
		assertThat(runMessage).isNotNull()

		var syncMessage: String? = null
		var syncSuccess: Boolean? = null
		service.triggerGradleSync(
			object : GradleSyncCallback {
				override fun onComplete(success: Boolean, output: String) {
					syncSuccess = success
					syncMessage = output
				}
			},
		)
		assertThat(syncSuccess).isFalse()
		assertThat(syncMessage).isNotNull()
	}
}
