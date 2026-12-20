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

package com.tom.rv2ide.quickbuild

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuickBuildArtifactStagerTest {

  @get:Rule val temp = TemporaryFolder()

  private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      entries.forEach { (name, body) ->
        zip.putNextEntry(ZipEntry(name))
        zip.write(body.toByteArray())
        zip.closeEntry()
      }
    }
    return out.toByteArray()
  }

  @Test
  fun extractsDaemonZipAndWritesStampLast() {
    val daemonDir = File(temp.root, "daemon")
    val daemonJar = File(daemonDir, "quickbuild-daemon.jar")
    val zip = zipOf("quickbuild-daemon.jar" to "jar-bytes", "dep.jar" to "dep-bytes")

    val extracted =
        QuickBuildArtifactStager.stageDaemonIfNeeded("stamp-1", daemonDir, daemonJar) {
          ByteArrayInputStream(zip)
        }

    assertTrue(extracted)
    assertTrue(daemonJar.isFile)
    assertTrue(File(daemonDir, "dep.jar").isFile)
    assertTrue(File(daemonDir, QuickBuildArtifactStager.DAEMON_STAMP_FILE).readText() == "stamp-1")

    // Same install stamp with the jar present: no re-extraction.
    val again =
        QuickBuildArtifactStager.stageDaemonIfNeeded("stamp-1", daemonDir, daemonJar) {
          error("must not re-extract")
        }
    assertFalse(again)

    // A new install stamp re-extracts.
    val reinstalled =
        QuickBuildArtifactStager.stageDaemonIfNeeded("stamp-2", daemonDir, daemonJar) {
          ByteArrayInputStream(zip)
        }
    assertTrue(reinstalled)
    assertTrue(File(daemonDir, QuickBuildArtifactStager.DAEMON_STAMP_FILE).readText() == "stamp-2")
  }

  @Test
  fun stageDaemonSkipsDownloadWhenAlreadyStaged() {
    val daemonDir = File(temp.root, "daemon")
    val daemonJar = File(daemonDir, "quickbuild-daemon.jar")
    val zip = zipOf("quickbuild-daemon.jar" to "jar-bytes")
    QuickBuildArtifactStager.stageDaemonIfNeeded("stamp-1", daemonDir, daemonJar) {
      ByteArrayInputStream(zip)
    }
    var ensured = 0

    val staged =
        QuickBuildArtifactStager.stageDaemon(
            "stamp-1",
            daemonDir,
            daemonJar,
            allowDownload = true,
            ensureArchive = {
              ensured++
              error("must not download when already staged")
            },
            openArchive = { error("must not re-extract when already staged") },
        )

    assertTrue(staged)
    assertEquals(0, ensured)
  }

  @Test
  fun stageDaemonSkipsBackgroundPrebuildUntilFirstUse() {
    val daemonDir = File(temp.root, "daemon")
    val daemonJar = File(daemonDir, "quickbuild-daemon.jar")
    var ensured = 0

    val staged =
        QuickBuildArtifactStager.stageDaemon(
            "stamp-1",
            daemonDir,
            daemonJar,
            allowDownload = false,
            ensureArchive = {
              ensured++
              error("background prebuild must not download")
            },
            openArchive = { error("nothing to extract") },
        )

    assertFalse(staged)
    assertEquals(0, ensured)
    assertFalse(daemonJar.exists())
  }

  @Test
  fun stageDaemonDownloadsOnceThenExtracts() {
    val daemonDir = File(temp.root, "daemon")
    val daemonJar = File(daemonDir, "quickbuild-daemon.jar")
    val archive = File(temp.root, "quickbuild-daemon.zip")
    archive.writeBytes(zipOf("quickbuild-daemon.jar" to "jar-bytes"))
    var ensured = 0

    val staged =
        QuickBuildArtifactStager.stageDaemon(
            "stamp-1",
            daemonDir,
            daemonJar,
            allowDownload = true,
            ensureArchive = {
              ensured++
              archive
            },
            openArchive = { it.inputStream() },
        )

    assertTrue(staged)
    assertEquals(1, ensured)
    assertTrue(daemonJar.isFile)
    assertEquals("jar-bytes", daemonJar.readText())
    assertEquals("stamp-1", File(daemonDir, QuickBuildArtifactStager.DAEMON_STAMP_FILE).readText())
  }

  @Test(expected = IOException::class)
  fun refusesZipEntriesEscapingTheDaemonDir() {
    val daemonDir = File(temp.root, "daemon")
    val evil = zipOf("../escape.txt" to "oops")
    QuickBuildArtifactStager.extractDaemonZip(ByteArrayInputStream(evil), daemonDir)
  }

  @Test
  fun initScriptEmbedsThePluginJarAndAppliesQuickBuildPlugin() {
    val jar = File(temp.root, "acs-quickbuild-plugin.jar")
    val script = QuickBuildArtifactStager.quickBuildInitScript(jar)

    assertTrue(script.contains("acs-quickbuild-plugin.jar"))
    assertTrue(script.contains("new File('"))
    assertTrue(script.contains("com.tom.rv2ide.gradle.QuickBuildPlugin"))
    assertTrue(script.contains("acs.quickbuild.enabled"))
    assertTrue(script.contains("buildscript.dependencies.add('classpath'"))
  }
}
