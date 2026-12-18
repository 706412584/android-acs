package org.appdevforall.codeonthego.plugins.manager.services

import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.projects.GradleProject
import com.tom.rv2ide.projects.IWorkspace
import com.tom.rv2ide.projects.ModuleProject
import com.tom.rv2ide.projects.android.AndroidModule
import com.tom.rv2ide.tooling.api.models.BuildVariantInfo
import com.tom.rv2ide.tooling.api.models.GradleTask
import org.appdevforall.codeonthego.plugins.services.GradleTaskInfo
import org.junit.Test
import java.io.File
import java.nio.file.Path

class IdeBuildServiceImplGetTasksTest {
	private fun task(
		projectPath: String,
		name: String,
		group: String? = null,
		description: String? = null,
	): GradleTask =
		GradleTask(
			name = name,
			description = description,
			group = group,
			path = if (projectPath == ":") ":$name" else "$projectPath:$name",
			displayName = null,
			isPublic = group != null,
			projectPath = projectPath,
		)

	private fun project(
		path: String,
		vararg tasks: GradleTask,
	): GradleProject =
		GradleProject(
			name = path.trimStart(':').ifEmpty { "root" },
			description = "",
			path = path,
			projectDir = File("/tmp/project$path"),
			buildDir = File("/tmp/project$path/build"),
			buildScript = File("/tmp/project$path/build.gradle"),
			tasks = tasks.toList(),
		)

	private fun workspace(
		root: GradleProject?,
		vararg subProjects: GradleProject,
	): IWorkspace =
		object : IWorkspace {
			override fun getProjectDir(): File = File("/tmp/project")

			override fun getRootProject(): GradleProject = root ?: error("no root project")

			override fun getSubProjects(): List<GradleProject> = subProjects.toList()

			override fun getProjectSyncIssues(): com.android.builder.model.v2.models.ProjectSyncIssues =
				error("not used")

			override fun getAndroidVariantSelections(): Map<String, BuildVariantInfo> = emptyMap()

			override fun findProject(path: String): GradleProject? =
				listOfNotNull(root).plus(subProjects).firstOrNull { it.path == path }

			override fun androidProjects(): Sequence<AndroidModule> = emptySequence()

			override fun findModuleForFile(file: Path, checkExistance: Boolean): ModuleProject? = null

			override fun findModuleForFile(file: File, checkExistance: Boolean): ModuleProject? = null

			override fun containsSourceFile(file: Path): Boolean = false

			override fun isAndroidResource(file: File): Boolean = false
		}

	@Test
	fun givenNoSyncedBuild_whenListingTasks_thenReturnsEmpty() {
		assertThat(IdeBuildServiceImpl.tasksOf(null)).isEmpty()
	}

	@Test
	fun givenRootAndModuleTasks_whenListingTasks_thenReturnsRootTasksFirst() {
		val ws =
			workspace(
				project(":", task(":", "printGreeting", "custom", "Prints a greeting")),
				project(":app", task(":app", "testDebugUnitTest", "verification", "Run unit tests")),
			)

		assertThat(IdeBuildServiceImpl.tasksOf(ws))
			.containsExactly(
				GradleTaskInfo(":printGreeting", "printGreeting", ":", "custom", "Prints a greeting"),
				GradleTaskInfo(":app:testDebugUnitTest", "testDebugUnitTest", ":app", "verification", "Run unit tests"),
			).inOrder()
	}

	@Test
	fun givenTaskWithoutGroupOrDescription_whenListingTasks_thenReportsNullNotEmpty() {
		val ws =
			workspace(
				null,
				project(":app", task(":app", "compileDebugKotlin"), task(":app", "lint", "", " ")),
			)

		val tasks = IdeBuildServiceImpl.tasksOf(ws)

		assertThat(tasks.map { it.group }).containsExactly(null, null)
		assertThat(tasks.map { it.description }).containsExactly(null, null)
	}

	@Test
	fun givenRootAlsoInSubProjects_whenListingTasks_thenEachTaskIsListedOnce() {
		val root = project(":", task(":", "secretHandshake", description = "Prints a greeting"))
		val ws =
			workspace(
				root,
				root,
				project(":app", task(":app", "secretHandshake", description = "Prints a greeting")),
			)

		assertThat(IdeBuildServiceImpl.tasksOf(ws).map { it.path })
			.containsExactly(":secretHandshake", ":app:secretHandshake")
			.inOrder()
	}

	@Test
	fun givenBuildWithoutRootProject_whenListingTasks_thenReturnsModuleTasksOnly() {
		val ws = workspace(null, project(":lib", task(":lib", "assemble", "build")))

		assertThat(IdeBuildServiceImpl.tasksOf(ws).map { it.path }).containsExactly(":lib:assemble")
	}
}
