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
 *
 *  Ported from CodeOnTheGo (appdevforall/CodeOnTheGo):
 *  app/src/androidTest/kotlin/org/appdevforall/codeonthego/app/strictmode/WhitelistEngineTest.kt
 */

package com.tom.rv2ide.app.strictmode

import android.os.strictmode.CustomViolation
import android.os.strictmode.DiskReadViolation
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WhitelistEngineTest {
  private lateinit var originalRules: List<WhitelistEngine.Rule>

  @Before
  fun install() {
    originalRules = WhitelistEngine.rules
    StrictModeManager.resetForTest()
    runBlocking {
      StrictModeManager.install(
          StrictModeConfig(
              enabled = true,
              isReprieveEnabled = false, // disable reprieve so that 'Crash' is the default decision
          ),
      )
    }
  }

  @After
  fun restoreRules() {
    WhitelistEngine.rules = originalRules
  }

  @Test
  fun evaluateReturnsAllowForWhitelistedViolation() {
    // add a custom whitelist rule
    WhitelistEngine.rules =
        buildStrictModeWhitelist {
          rule {
            ofType<DiskReadViolation>()
            allow("")
            matchFramesInOrder(
                FrameMatcher.classAndMethod("com.example.SomeClass", "someMethod"),
            )
          }
        }

    // create a frame that matches the whitelist rule
    val violatingFrames =
        listOf(
            stackTraceElement(
                "com.example.SomeOtherClass",
                "someOtherMethod",
                "SomeOtherClass.java",
                1,
            ),
            stackTraceElement("com.example.SomeClass", "someMethod", "SomeClass.java", 1),
            stackTraceElement(
                "com.example.AnotherClass",
                "anotherMethod",
                "AnotherClass.java",
                1,
            ),
        )

    // verify that the violation is allowed
    val violation = createViolation<DiskReadViolation>(violatingFrames)
    val decision = WhitelistEngine.evaluate(violation)
    assertThat(decision).isInstanceOf(WhitelistEngine.Decision.Allow::class.java)
  }

  @Test
  fun evaluateReturnsCrashForNonWhitelistedViolation() {
    // disable the whitelist
    WhitelistEngine.rules = emptyList()

    val frames =
        listOf(
            stackTraceElement(
                className = "com.example.SomeClass",
                methodName = "someMethod",
                fileName = "SomeClass.java",
                lineNumber = 1,
            ),
        )

    val violation = createViolation<DiskReadViolation>(frames)
    val decision = WhitelistEngine.evaluate(violation)
    assertEquals(WhitelistEngine.Decision.Crash, decision)
  }

  @Test
  fun evaluateReturnsAllowForOplusUIFirstDiskReadViolation() {
    // ACS 实测/依据：vendor/框架规则（CoGo 同源）
    val violatingFrames =
        listOf(
            // Minimal "realistic" prelude (as in GlitchTip)
            stackTraceElement(
                "android.os.StrictMode\$AndroidBlockGuardPolicy",
                "onReadFromDisk",
                "StrictMode.java",
                1772,
            ),
            stackTraceElement("libcore.io.BlockGuardOs", "access", "BlockGuardOs.java", 74),
            stackTraceElement(
                "java.io.UnixFileSystem",
                "checkAccess",
                "UnixFileSystem.java",
                337,
            ),
            // Whitelisted sequence (adjacent, in-order)
            stackTraceElement("java.io.File", "exists", "File.java", 829),
            stackTraceElement("com.oplus.uifirst.Utils", "writeProcNode", "Utils.java", 139),
            stackTraceElement(
                "com.oplus.uifirst.OplusUIFirstManager",
                "writeProcNode",
                "OplusUIFirstManager.java",
                382,
            ),
            stackTraceElement(
                "com.oplus.uifirst.OplusUIFirstManager",
                "setBinderThreadUxFlag",
                "OplusUIFirstManager.java",
                877,
            ),
            // Minimal tail (system server / wm - optional but matches GlitchTip shape)
            stackTraceElement(
                "com.android.server.wm.ActivityRecordExtImpl",
                "hookSetBinderUxFlag",
                "ActivityRecordExtImpl.java",
                3008,
            ),
        )

    val violation = createViolation<DiskReadViolation>(violatingFrames)
    val decision = WhitelistEngine.evaluate(violation)

    assertThat(decision).isInstanceOf(WhitelistEngine.Decision.Allow::class.java)

    val allow = decision as WhitelistEngine.Decision.Allow
    assertThat(allow.reason).contains("Oplus")
  }
}
