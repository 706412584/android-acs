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
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FeatureFlagsTest {

  @get:Rule val tmp = TemporaryFolder()

  @After
  fun tearDown() {
    FeatureFlags.resetForTest()
  }

  @Test
  fun initializeReadsOnceAndRefreshReplacesSnapshot() = runBlocking {
    val downloads = tmp.newFolder("downloads")
    var reads = 0
    FeatureFlags.resetForTest()
    FeatureFlags.flagFileResolver = { name ->
      reads++
      File(downloads, name)
    }

    FeatureFlags.initialize()
    val readsAfterFirst = reads
    assertTrue(readsAfterFirst > 0)
    assertFalse(FeatureFlags.isExperimentsEnabled)
    assertFalse(FeatureFlags.isPardonEnabled)

    // 文件变化但未 refresh：initialize 不再读盘。
    File(downloads, "AndroidIDE-ACS.exp").writeText("")
    FeatureFlags.initialize()
    assertFalse(FeatureFlags.isExperimentsEnabled)
    assertTrue(reads == readsAfterFirst)

    // refresh 强制重读。
    FeatureFlags.refresh()
    assertTrue(FeatureFlags.isExperimentsEnabled)
    assertTrue(reads > readsAfterFirst)
  }

  @Test
  fun failedReadDoesNotLatch() = runBlocking {
    val downloads = tmp.newFolder("downloads")
    var fail = true
    FeatureFlags.resetForTest()
    FeatureFlags.flagFileResolver = { name ->
      if (fail) throw IOException("storage unavailable")
      File(downloads, name)
    }

    FeatureFlags.initialize()
    assertFalse(FeatureFlags.isPardonEnabled)

    File(downloads, "AndroidIDE-ACS.a2s2").writeText("")
    fail = false
    FeatureFlags.initialize()
    assertTrue(FeatureFlags.isPardonEnabled)
  }

  @Test
  fun individualFlagsAreReadIndependently() = runBlocking {
    val downloads = tmp.newFolder("downloads")
    FeatureFlags.resetForTest()
    FeatureFlags.flagFileResolver = { File(downloads, it) }
    File(downloads, "AndroidIDE-ACS.a3s19").writeText("")
    File(downloads, "AndroidIDE-ACS.logd").writeText("")

    FeatureFlags.initialize()
    assertTrue(FeatureFlags.isReprieveEnabled)
    assertTrue(FeatureFlags.isDebugLoggingEnabled)
    assertFalse(FeatureFlags.isPardonEnabled)
    assertFalse(FeatureFlags.isExperimentsEnabled)
  }
}
