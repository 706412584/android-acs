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
