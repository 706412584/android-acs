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

package com.tom.rv2ide.utils

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExperimentsTest {

  @get:Rule val tmp = TemporaryFolder()

  @After
  fun tearDown() {
    FeatureFlags.resetForTest()
    FeatureFlags.flagFileResolver = { File(File(tmp.root, "downloads"), it) }
  }

  private fun useDownloads(dir: File) {
    FeatureFlags.resetForTest()
    dir.mkdirs()
    FeatureFlags.flagFileResolver = { File(dir, it) }
  }

  @Test
  fun experimentsFollowTheSentinelFile() = runBlocking {
    val downloads = tmp.newFolder("downloads")
    useDownloads(downloads)
    FeatureFlags.initialize()
    assertFalse(Experiments.enabled)
    Experiment.entries.forEach { assertFalse(Experiments.isOn(it)) }

    File(downloads, "AndroidIDE-ACS.exp").writeText("")
    FeatureFlags.refresh()
    assertTrue(Experiments.enabled)
    Experiment.entries.forEach { assertTrue(Experiments.isOn(it)) }

    File(downloads, "AndroidIDE-ACS.exp").delete()
    FeatureFlags.refresh()
    assertFalse(Experiments.enabled)
  }

  @Test
  fun everyExperimentHasAGithubTrackingIssueReference() {
    Experiment.entries.forEach { experiment ->
      assertTrue(
          "Experiment.${experiment.name} tracking '${experiment.tracking}' must match #<number>",
          Experiment.TRACKING_PATTERN.matches(experiment.tracking),
      )
      assertTrue(experiment.label.isNotBlank())
    }
  }
}
