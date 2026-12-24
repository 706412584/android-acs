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

package com.tom.rv2ide.services.builder

import com.tom.rv2ide.projects.IWorkspace
import com.tom.rv2ide.tooling.api.ToolingConfig
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Where a project's Gradle build output goes when it is moved off the FUSE-backed project folder
 * (ADFA-4930): `<noBackupFilesDir>/gradle-build/<projectKey>/`, keyed by the same function as the
 * project's other app-private trees. App-private f2fs makes warm builds noticeably faster.
 *
 * <p>Ported from CodeOnTheGo (appdevforall/CodeOnTheGo) `BuildOutputLocation`.
 *
 * <p>The synced project model is the record of where output goes. Every sync relocates; a build
 * follows the model ([modelRelocated]), so it writes where the model (APK listing file, classpath)
 * looks, and a sync that fails leaves both as they were. An existing project's cached model builds
 * into the project folder until its next sync ([syncPending]).
 */
object BuildOutputLocation {
  /** Parent of every project's tree, under `noBackupFilesDir`. */
  const val DIR_NAME = "gradle-build"

  /** Holds the project's canonical path, so a sweep can find trees whose project is gone. */
  const val PROJECT_PATH_FILE = "project-path"

  /** Written in a tree once a sync has succeeded and its model is loaded; see [syncCanRelocate]. */
  const val RELOCATING_SYNC_FILE = "relocating-sync"

  private const val KOTLIN_PERSISTENT_DIR = "kotlin.project.persistent.dir"
  private const val WATCH_FS = "--watch-fs"
  private const val NO_WATCH_FS = "--no-watch-fs"
  private const val PROJECT_CACHE_DIR = "--project-cache-dir"

  /** Where Android mounts storage volumes: internal storage, and each SD card or USB drive. */
  private val STORAGE_ROOT = File("/storage")

  /**
   * @param noBackupDir the app's `noBackupFilesDir`.
   * @param projectDir the project's root directory.
   * @return the project's tree; computed, not created. Keyed by the canonical path, so every
   *   spelling of the project's path (`/sdcard` against `/storage/emulated/0`) names the same tree.
   */
  fun treeFor(
    noBackupDir: File,
    projectDir: File,
  ): File =
    File(
      File(noBackupDir, DIR_NAME),
      ProjectStorageKey.of(File(projectDir.canonicalProjectLocation())),
    )

  /**
   * The Gradle arguments that send a project's build output into [tree]: every project's build
   * directory (set by the init script), the project cache that is otherwise `.gradle/`, and
   * Kotlin's `.kotlin/`. Kotlin Gradle plugins that predate that property ignore it.
   *
   * <p>They end with `--no-watch-fs`, which overrides `org.gradle.vfs.watch=true` in a project's
   * `gradle.properties`: Gradle refuses `--project-cache-dir` with file-system watching turned on.
   * [withoutWatchConflict] removes `--watch-fs` wherever it sits.
   */
  fun gradleArgs(tree: File): List<String> =
    listOf(
      "-P${ToolingConfig.PROPERTY_BUILD_OUTPUT_DIR}=${tree.absolutePath}",
      PROJECT_CACHE_DIR,
      File(tree, "project-cache").absolutePath,
      "-P$KOTLIN_PERSISTENT_DIR=${File(tree, "kotlin").absolutePath}",
      NO_WATCH_FS,
    )

  /**
   * The arguments a sync passes so it relocates, or none when [tree] cannot be written ([prepare]);
   * the sync then keeps output in the project folder. Records nothing: the sync has not run yet,
   * and one that fails or is cancelled leaves the model as it was, so the offer of another must
   * stand. Its success is recorded after its model loads ([recordRelocatingSync]).
   */
  fun syncArgs(
    tree: File,
    projectDir: File,
  ): List<String> = if (prepare(tree, projectDir)) gradleArgs(tree) else emptyList()

  /**
   * 同步时是否传重定向参数：[privateOutput] 为 true 时用 [syncArgs]（创建树并返回参数），
   * false（构建产物位置 = 工程目录）时返回空列表，由 Gradle 使用工程目录里的默认位置。
   * 无论哪种，构建本身仍跟随已同步的 model（见 [gradleArgs] 的调用方）。
   */
  fun syncArgsForMode(
    privateOutput: Boolean,
    tree: File,
    projectDir: File,
  ): List<String> = if (privateOutput) syncArgs(tree, projectDir) else emptyList()

  /** Whether a sync's or build's arguments relocate its output, from [gradleArgs]. */
  fun isRelocating(args: List<String>): Boolean = args.any { it.startsWith("-P${ToolingConfig.PROPERTY_BUILD_OUTPUT_DIR}=") }

  /**
   * Drops `--watch-fs` from a build's complete argument list when it also relocates the project
   * cache, so the build does not fail whatever order the tuner's and these arguments are in.
   */
  fun withoutWatchConflict(args: List<String>): List<String> = if (PROJECT_CACHE_DIR in args) args.filterNot { it == WATCH_FS } else args

  /**
   * Drops our `--project-cache-dir <path>` pair from [args] when a slim request brings its own
   * (`SlimBuildRequest` includes `--project-cache-dir` and `-Pacs.slim.request=`): duplicate
   * `--project-cache-dir` would make Gradle reject the build or break slim's cache isolation.
   * The rest of the relocation args (`-Pacs.build.outputDir`, Kotlin persistent dir,
   * `--no-watch-fs`) stay.
   */
  fun withoutProjectCacheDir(args: List<String>): List<String> {
    val filtered = ArrayList<String>(args.size)
    var i = 0
    while (i < args.size) {
      val arg = args[i]
      if (arg == PROJECT_CACHE_DIR) {
        i++
        if (i < args.size && !args[i].startsWith("-")) {
          i++
        }
      } else {
        filtered.add(arg)
        i++
      }
    }
    return filtered
  }

  /**
   * Creates [tree] and records [projectDir] in it, canonically: a project deleted through its real
   * path must still match a marker written while it was opened through a symlink.
   *
   * @return false when [tree] or its marker cannot be written; a sync then keeps output in the
   *   project folder.
   */
  fun prepare(
    tree: File,
    projectDir: File,
  ): Boolean {
    if (!tree.isDirectory && !tree.mkdirs()) return false
    val marker = File(tree, PROJECT_PATH_FILE)
    val path = projectDir.canonicalProjectLocation()
    return try {
      if (!marker.isFile || marker.readText() != path) marker.writeText(path)
      true
    } catch (e: IOException) {
      false
    }
  }

  /**
   * Deletes the trees of [projectDir], matched by their [PROJECT_PATH_FILE] marker rather than by
   * key, so a path spelled differently (`/sdcard` against `/storage/emulated/0`) still matches.
   * Call it when the user deletes the project.
   *
   * @return how many trees were deleted.
   */
  fun removeTreesOf(
    noBackupDir: File,
    projectDir: File,
  ): Int {
    val location = projectDir.canonicalProjectLocation()
    return deleteTreesWhere(noBackupDir) { _, project ->
      project.canonicalProjectLocation() == location
    }
  }

  /**
   * Deletes the trees of projects that no longer exist, such as a project deleted, moved or renamed
   * outside the IDE, or deleted with the folder holding it. A project on a volume that is not
   * mounted is not gone, and a tree without a marker is left alone. Runs on a background thread at
   * startup.
   *
   * @param volumesRoot where storage volumes are mounted; tests pass their own.
   * @return how many trees were deleted.
   */
  fun sweep(
    noBackupDir: File,
    volumesRoot: File = STORAGE_ROOT,
  ): Int = deleteTreesWhere(noBackupDir) { _, project -> isGone(project, volumesRoot) }

  /**
   * Whether [project] was deleted. With its parent folder still there, the deleted-directory rule
   * decides. With the parent missing too, the nearest folder that exists decides: a readable folder
   * on a volume means the folders were deleted, while [volumesRoot] itself means the volume is not
   * mounted.
   */
  private fun isGone(
    project: File,
    volumesRoot: File,
  ): Boolean {
    if (project.isDeletedProjectDirectory()) return true
    if (project.exists()) return false
    val nearest =
      generateSequence(project.parentFile) { it.parentFile }.firstOrNull { it.exists() }
        ?: return false
    return try {
      val ancestor = nearest.canonicalFile
      val root = volumesRoot.canonicalFile
      ancestor != root && ancestor.startsWith(root) && ancestor.isDirectory && ancestor.canRead()
    } catch (e: IOException) {
      false
    }
  }

  private fun deleteTreesWhere(
    noBackupDir: File,
    isOrphan: (tree: File, project: File) -> Boolean,
  ): Int =
    trees(noBackupDir).count { tree ->
      val project = projectOf(tree)
      project != null && isOrphan(tree, project) && deleteTree(tree)
    }

  /** 一个工程树的占用信息（[projectPath] 来自 `project-path` 标记，可能缺失）。 */
  data class TreeUsage(
    val tree: File,
    val projectPath: String?,
    val bytes: Long,
  )

  /** 应用私有目录下所有工程树（不含指向目录的符号链接）。 */
  fun trees(noBackupDir: File): List<File> =
    File(noBackupDir, DIR_NAME)
      .listFiles { file -> Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) }
      ?.toList() ?: emptyList()

  /** 各工程树的占用，从大到小；不跟随符号链接。 */
  fun usage(noBackupDir: File): List<TreeUsage> =
    trees(noBackupDir)
      .map { TreeUsage(it, projectOf(it)?.path, sizeOf(it)) }
      .sortedByDescending { it.bytes }

  /** 所有工程树的总占用字节数；不跟随符号链接。 */
  fun totalUsage(noBackupDir: File): Long = trees(noBackupDir).sumOf { sizeOf(it) }

  /** 目录 [tree] 下常规文件的总字节数；不跟随符号链接，读不了的条目跳过。 */
  fun sizeOf(tree: File): Long {
    if (!tree.isDirectory) return 0
    var total = 0L
    try {
      Files.walkFileTree(
        tree.toPath(),
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(
            file: Path,
            attrs: BasicFileAttributes,
          ): FileVisitResult {
            if (attrs.isRegularFile) total += attrs.size()
            return FileVisitResult.CONTINUE
          }

          override fun visitFileFailed(
            file: Path,
            exc: IOException,
          ): FileVisitResult = FileVisitResult.CONTINUE
        },
      )
    } catch (_: IOException) {
      // Partial read: return what was counted so far.
    } catch (_: SecurityException) {
      // Same as above: unreadable entries contribute nothing.
    }
    return total
  }

  /**
   * 删除 [noBackupDir] 下选中的工程树（设置里的「清理工程构建缓存」可多选列表）；只接受直接位于
   * `gradle-build` 下的目录，其它路径忽略，不跟随符号链接。
   *
   * @return 删除的树数量。
   */
  fun clearSelected(
    noBackupDir: File,
    selected: Collection<File>,
  ): Int {
    val parent = File(noBackupDir, DIR_NAME).absoluteFile.normalize()
    return selected.count { tree ->
      tree.absoluteFile.normalize().parentFile == parent &&
        Files.isDirectory(tree.toPath(), LinkOption.NOFOLLOW_LINKS) &&
        deleteTree(tree)
    }
  }

  /**
   * 删除 [noBackupDir] 下的全部工程树（设置里的「清理工程构建缓存」），包括缺少标记的残留树；
   * 不跟随符号链接。
   *
   * @return 删除的树数量。
   */
  fun clearAll(noBackupDir: File): Int = clearSelected(noBackupDir, trees(noBackupDir))

  /** 删除 [tree] 里的「已重定向同步」标记：工程目录模式同步成功后，旧的私有目录结论失效。 */
  fun clearRelocatingSync(tree: File) {
    File(tree, RELOCATING_SYNC_FILE).delete()
  }

  /**
   * Deletes [tree] with its marker last: a deletion that stops part-way keeps the marker, so the
   * next sweep can still tell whose tree it is and finish the job. A build can leave symlinks in its
   * output, so the deletion never follows one out of the tree.
   */
  private fun deleteTree(tree: File): Boolean {
    val marker = File(tree, PROJECT_PATH_FILE)
    val contents = tree.listFiles() ?: return false
    val deleted =
      contents.filter { it != marker }.map { deleteWithoutFollowingLinks(it) }.all { it }
    return deleted && (!marker.exists() || marker.delete()) && tree.delete()
  }

  /** The project [tree] belongs to, from its marker, or null when the marker is missing or unreadable. */
  private fun projectOf(tree: File): File? =
    try {
      File(tree, PROJECT_PATH_FILE)
        .takeIf { it.isFile }
        ?.readText()
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
    } catch (e: IOException) {
      null
    }

  /**
   * Whether a synced model's build directory lies in [tree], meaning the sync that produced the
   * model relocated that project's build output.
   *
   * @param modelBuildDir a project's build directory in the synced model.
   * @param tree the project's tree, from [treeFor].
   */
  fun isRelocated(
    modelBuildDir: File,
    tree: File,
  ): Boolean = modelBuildDir.absoluteFile.normalize().startsWith(tree.absoluteFile.normalize())

  /**
   * Whether the synced model of the project was produced by a relocating sync, or null when no
   * model is loaded: [isRelocated] for any of its projects. A build script that sets its own build
   * directory overrides the relocation for that project alone, the root's included, while the model
   * still puts every other project's output in the tree; a build must relocate then too, or it
   * writes where the model does not look.
   *
   * @param noBackupDir the app's `noBackupFilesDir`.
   * @param projectDir the project's root directory.
   * @param workspace the synced model of the project (use `ProjectManagerImpl.getWorkspaceFor` for
   *   non-active sessions; the active workspace is not enough in a multi-tab editor).
   */
  fun modelRelocated(
    noBackupDir: File,
    projectDir: File,
    workspace: IWorkspace? = null,
  ): Boolean? =
    workspace?.let { model ->
      val tree = treeFor(noBackupDir, projectDir)
      (listOf(model.getRootProject()) + model.getSubProjects()).any {
        isRelocated(it.buildDir, tree)
      }
    }

  /**
   * Whether the synced model still builds into the project folder, so the next sync would move the
   * build output. False without a model: there is nothing to move yet.
   */
  fun syncPending(modelRelocated: Boolean?): Boolean = modelRelocated == false

  /**
   * Records in [tree] that a sync succeeded, once its model is loaded. Every sync relocates when
   * [tree] can be written ([syncArgs]), so after one succeeds another changes nothing. A failure to
   * write is ignored: the offer then repeats.
   */
  fun recordRelocatingSync(tree: File) {
    try {
      File(tree, RELOCATING_SYNC_FILE).createNewFile()
    } catch (e: IOException) {
      // Unrecorded; the next sync tries again.
    }
  }

  /**
   * Whether a sync could still move the build output of a project whose model builds into the
   * project folder ([syncPending]), so offering one is worth it. Not when a sync already succeeded
   * ([recordRelocatingSync]) and its model still did not relocate, as when every build script sets
   * its own build directory; and not when [tree] cannot be written, as a sync then keeps the output
   * in the project folder. Offering then would repeat after every sync and every open. Creates
   * [tree] when it is missing ([prepare]); runs on a background thread.
   */
  fun syncCanRelocate(
    tree: File,
    projectDir: File,
  ): Boolean = !File(tree, RELOCATING_SYNC_FILE).exists() && prepare(tree, projectDir)
}
