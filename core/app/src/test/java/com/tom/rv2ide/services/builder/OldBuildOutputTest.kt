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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 回归守护（ADFA-4930 移植）：一次性清理工程目录里残留的旧构建产物。 */
class OldBuildOutputTest {

  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun findAndRemoveOnceDeletesStaleFoldersAndRecordsMarker() {
    val noBackup = tmp.newFolder("no-backup")
    val rootDir = tmp.newFolder("proj")
    val appDir = File(rootDir, "app").apply { mkdirs() }
    val tree = BuildOutputLocation.treeFor(noBackup, rootDir)
    val rootBuildInTree = File(tree, "main/root-1234").apply { mkdirs() }
    val appBuildInTree = File(tree, "main/app-5678").apply { mkdirs() }

    val stale =
        listOf(
            File(rootDir, "build").apply { mkdirs(); File(this, "old.apk").writeText("x") },
            File(appDir, "build").apply { mkdirs() },
            File(rootDir, ".gradle").apply { mkdirs() },
            File(rootDir, ".kotlin").apply { mkdirs() },
            File(rootDir, "buildSrc/.kotlin").apply { mkdirs() },
        )

    val found =
        OldBuildOutput.find(
            rootDir,
            tree,
            listOf(rootDir, appDir),
            listOf(rootBuildInTree, appBuildInTree),
        )
    assertEquals(stale.map { it.absoluteFile.normalize() }.toSet(), found.map { it.absoluteFile.normalize() }.toSet())

    val removed =
        OldBuildOutput.removeOnce(
            tree,
            rootDir,
            listOf(rootDir, appDir),
            listOf(rootBuildInTree, appBuildInTree),
        )
    assertEquals(stale.size, removed)
    assertTrue(stale.none { it.exists() })
    assertTrue(rootDir.isDirectory)
    assertTrue(File(tree, OldBuildOutput.REMOVED_FILE).isFile)

    // 只清一次。
    assertEquals(
        0,
        OldBuildOutput.removeOnce(
            tree,
            rootDir,
            listOf(rootDir, appDir),
            listOf(rootBuildInTree, appBuildInTree),
        ),
    )
  }

  @Test
  fun findKeepsBuildFolderOfProjectThatDidNotRelocate() {
    val noBackup = tmp.newFolder("no-backup")
    val rootDir = tmp.newFolder("proj")
    val appDir = File(rootDir, "app").apply { mkdirs() }
    val tree = BuildOutputLocation.treeFor(noBackup, rootDir)
    val rootBuildInTree = File(tree, "main/root-1234").apply { mkdirs() }
    // app 模块的 build 仍在工程目录（模型未重定向该模块）。
    val appBuild = File(appDir, "build").apply { mkdirs() }

    val found =
        OldBuildOutput.find(
            rootDir,
            tree,
            listOf(rootDir, appDir),
            listOf(rootBuildInTree, appBuild),
        )
    assertFalse(found.any { it.absoluteFile.normalize() == appBuild.absoluteFile.normalize() })
    assertTrue(appBuild.isDirectory)
  }
}
