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

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 回归守护（ADFA-4930 移植）：[BuildOutputLocation] 与 [ProjectStorageKey] 的参数、目录键、
 * 旧产物清理、启动清扫与同步引导语义。
 */
class BuildOutputLocationTest {

  @get:Rule val tmp = TemporaryFolder()

  private fun sha256Prefix(identity: String): String =
      MessageDigest
          .getInstance("SHA-256")
          .digest(identity.toByteArray(Charsets.UTF_8))
          .joinToString("") { "%02x".format(it) }
          .take(16)

  private fun project(name: String = "MyApp"): File = File(tmp.root, name).apply { mkdirs() }

  @Test
  fun storageKeyIsStablePathDependentAndSanitized() {
    val p1 = project("MyApp")
    val p2 = File(tmp.newFolder("other"), "MyApp").apply { mkdirs() }

    val k1 = ProjectStorageKey.of(p1)
    assertEquals(k1, ProjectStorageKey.of(p1))
    assertNotEquals(k1, ProjectStorageKey.of(p2))
    assertEquals("MyApp-${sha256Prefix(p1.absoluteFile.normalize().path)}", k1)

    val special = File(tmp.root, "My App!\u4e2d\u6587").apply { mkdirs() }
    assertTrue(ProjectStorageKey.of(special).startsWith("My_App_\u4e2d\u6587-"))

    val long = File(tmp.root, "x".repeat(80)).apply { mkdirs() }
    assertEquals(40, ProjectStorageKey.of(long).substringBeforeLast('-').length)
  }

  @Test
  fun gradleArgsRelocateBuildDirCacheAndKotlinDir() {
    val noBackup = tmp.newFolder("no-backup")
    val p = project()
    val tree = BuildOutputLocation.treeFor(noBackup, p)

    assertEquals(File(File(noBackup, BuildOutputLocation.DIR_NAME), ProjectStorageKey.of(File(p.canonicalPath))), tree)

    assertEquals(
        listOf(
            "-Pacs.build.outputDir=${tree.absolutePath}",
            "--project-cache-dir",
            File(tree, "project-cache").absolutePath,
            "-Pkotlin.project.persistent.dir=${File(tree, "kotlin").absolutePath}",
            "--no-watch-fs",
        ),
        BuildOutputLocation.gradleArgs(tree),
    )
    assertTrue(BuildOutputLocation.isRelocating(BuildOutputLocation.gradleArgs(tree)))
    assertFalse(BuildOutputLocation.isRelocating(listOf("assembleDebug")))
  }

  @Test
  fun withoutWatchConflictDropsWatchFsOnlyWhenRelocatingCache() {
    assertEquals(
        listOf("--project-cache-dir", "x", "--no-watch-fs"),
        BuildOutputLocation.withoutWatchConflict(
            listOf("--watch-fs", "--project-cache-dir", "x", "--no-watch-fs")),
    )
    assertEquals(
        listOf("--watch-fs", "assembleDebug"),
        BuildOutputLocation.withoutWatchConflict(listOf("--watch-fs", "assembleDebug")),
    )
  }

  @Test
  fun withoutProjectCacheDirDropsOnlyOurCachePair() {
    val args =
        listOf(
            "-Pacs.build.outputDir=/tmp/tree",
            "--project-cache-dir",
            "/tmp/tree/project-cache",
            "-Pkotlin.project.persistent.dir=/tmp/tree/kotlin",
            "--no-watch-fs",
        )
    assertEquals(
        listOf(
            "-Pacs.build.outputDir=/tmp/tree",
            "-Pkotlin.project.persistent.dir=/tmp/tree/kotlin",
            "--no-watch-fs",
        ),
        BuildOutputLocation.withoutProjectCacheDir(args),
    )
  }

  @Test
  fun prepareRecordsCanonicalProjectPathAndSyncCanRelocateStopsAfterRecord() {
    val noBackup = tmp.newFolder("no-backup")
    val p = project()
    val tree = BuildOutputLocation.treeFor(noBackup, p)

    assertFalse(tree.exists())
    assertTrue(BuildOutputLocation.syncArgs(tree, p).isNotEmpty())
    assertTrue(tree.isDirectory)
    assertEquals(p.canonicalPath, File(tree, BuildOutputLocation.PROJECT_PATH_FILE).readText())
    assertTrue(BuildOutputLocation.syncCanRelocate(tree, p))

    BuildOutputLocation.recordRelocatingSync(tree)
    assertTrue(File(tree, BuildOutputLocation.RELOCATING_SYNC_FILE).isFile)
    assertFalse(BuildOutputLocation.syncCanRelocate(tree, p))
  }

  @Test
  fun syncPendingOnlyWhenModelExistsAndDoesNotRelocate() {
    assertFalse(BuildOutputLocation.syncPending(null))
    assertFalse(BuildOutputLocation.syncPending(true))
    assertTrue(BuildOutputLocation.syncPending(false))
  }

  @Test
  fun isRelocatedChecksModelBuildDirWithinTree() {
    val noBackup = tmp.newFolder("no-backup")
    val p = project()
    val tree = BuildOutputLocation.treeFor(noBackup, p)

    assertTrue(BuildOutputLocation.isRelocated(File(tree, "main/root-1234"), tree))
    assertFalse(BuildOutputLocation.isRelocated(File(p, "build"), tree))
  }

  @Test
  fun removeTreesOfDeletesOnlyTheGivenProjectTree() {
    val noBackup = tmp.newFolder("no-backup")
    val p1 = project("One")
    val p2 = project("Two")
    val t1 = BuildOutputLocation.treeFor(noBackup, p1)
    val t2 = BuildOutputLocation.treeFor(noBackup, p2)
    BuildOutputLocation.prepare(t1, p1)
    BuildOutputLocation.prepare(t2, p2)

    assertEquals(1, BuildOutputLocation.removeTreesOf(noBackup, p1))
    assertFalse(t1.exists())
    assertTrue(t2.isDirectory)
  }

  @Test
  fun sweepDeletesTreesOfDeletedProjectsButKeepsLiveOnes() {
    val noBackup = tmp.newFolder("no-backup")
    val live = project("Live")
    val parent = tmp.newFolder("deleted-parent")
    val gone = File(parent, "Gone").apply { mkdirs() }
    val goneTree = BuildOutputLocation.treeFor(noBackup, gone)
    BuildOutputLocation.prepare(goneTree, gone)
    val liveTree = BuildOutputLocation.treeFor(noBackup, live)
    BuildOutputLocation.prepare(liveTree, live)

    // 工程目录被删掉，父目录还在 → 视为已删除。
    assertTrue(gone.delete())

    assertEquals(1, BuildOutputLocation.sweep(noBackup, tmp.root))
    assertFalse(goneTree.exists())
    assertTrue(liveTree.isDirectory)
  }
}
