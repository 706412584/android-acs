/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.services.builder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * x86-64 架构失败签名的识别（背景与实测证据见 SKILL.md android-native-build：
 * Google SDK 仓库的 cmake/ndk 宿主包只有 x86-64，arm64 设备上 exec 失败后
 * /bin/sh 把 ELF 当脚本解析，或 CMake 探测不到可运行的编译器）。
 */
class NativeBuildFailureHintsTest {

  // ---- CMake 签名命中 ----

  @Test
  fun cmakeExecFailureByExactSignature() {
    val line =
        "/data/user/0/dev.acs.ide/files/home/android-sdk/cmake/3.22.1/bin/cmake: " +
            "1: Syntax error: \")\" unexpected"
    assertEquals(NativeBuildFailureHints.CMAKE_HINT, NativeBuildFailureHints.hintFor(line))
  }

  @Test
  fun cmakeSyntaxErrorQualifiedByCmakePath() {
    // 不带引号括号的变体：同时含 syntax error 与 bin/cmake 即命中
    val line = ".../android-sdk/cmake/3.22.1/bin/cmake: 1: Syntax error: word unexpected"
    assertEquals(NativeBuildFailureHints.CMAKE_HINT, NativeBuildFailureHints.hintFor(line))
  }

  // ---- NDK 签名命中 ----

  @Test
  fun ndkCompilerIdentificationUnknown() {
    val line =
        "-- The C compiler identification is unknown\n" +
            "CMake Error at /project/app/src/main/cpp/CMakeLists.txt:3 (project)"
    assertEquals(NativeBuildFailureHints.NDK_HINT, NativeBuildFailureHints.hintFor(line))
  }

  @Test
  fun ndkNotAFullPathToCompiler() {
    val line =
        "CMake Error at CMakeLists.txt: The clang at " +
            "/data/.../ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/clang " +
            "is not a full path to an existing compiler tool."
    assertEquals(NativeBuildFailureHints.NDK_HINT, NativeBuildFailureHints.hintFor(line))
  }

  // ---- 无关行返回 null ----

  @Test
  fun unrelatedLinesReturnNull() {
    assertNull(NativeBuildFailureHints.hintFor("BUILD FAILED in 12s"))
    assertNull(NativeBuildFailureHints.hintFor("e: file.kt: (12, 5): unresolved reference"))
    assertNull(
        NativeBuildFailureHints.hintFor(
            "CMake Error at CMakeLists.txt:5 (add_library): syntax error"))
    assertNull(NativeBuildFailureHints.hintFor(""))
  }

  // ---- 两个签名互不误报 ----

  @Test
  fun cmakeSignatureDoesNotTriggerNdkHint() {
    val line = "/.../bin/cmake: 1: Syntax error: \")\" unexpected"
    assertNotEquals(NativeBuildFailureHints.NDK_HINT, NativeBuildFailureHints.hintFor(line))
  }

  @Test
  fun ndkSignatureDoesNotTriggerCmakeHint() {
    val line = "The C compiler identification is unknown"
    assertNotEquals(NativeBuildFailureHints.CMAKE_HINT, NativeBuildFailureHints.hintFor(line))
  }

  // ---- 提示行自身不再触发（接入点防重入的前提） ----

  @Test
  fun emittedHintLineItselfDoesNotMatchAgain() {
    assertNull(NativeBuildFailureHints.hintFor("⚠ " + NativeBuildFailureHints.CMAKE_HINT))
    assertNull(NativeBuildFailureHints.hintFor("⚠ " + NativeBuildFailureHints.NDK_HINT))
  }

  // ---- 去重 tracker（审查 R7：NativeHintTracker 提为 internal 后可直接单测） ----

  @Test
  fun trackerEmitsEachSignatureOncePerRound() {
    val tracker = GradleBuildService.NativeHintTracker()
    val cmakeLine =
        "/data/.../cmake/3.22.1/bin/cmake: 1: Syntax error: \")\" unexpected"
    val ndkLine = "-- The C compiler identification is unknown"

    assertEquals(NativeBuildFailureHints.CMAKE_HINT, tracker.hintIfUnseen(cmakeLine))
    // 同签名第二次出现不再提示
    assertNull(tracker.hintIfUnseen(cmakeLine))
    // 另一签名仍可提示
    assertEquals(NativeBuildFailureHints.NDK_HINT, tracker.hintIfUnseen(ndkLine))
    assertNull(tracker.hintIfUnseen(ndkLine))
    assertNull(tracker.hintIfUnseen("无关行"))

    // 新一轮构建（prepareBuild）重置：同签名再次可提示
    tracker.reset()
    assertEquals(NativeBuildFailureHints.CMAKE_HINT, tracker.hintIfUnseen(cmakeLine))
  }
}
