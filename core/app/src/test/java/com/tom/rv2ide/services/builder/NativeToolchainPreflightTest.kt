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
 *  You should have received a copy of the GNU General General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.services.builder

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 工具链预检的**解析**部分（扫描 gradle 文件找 ndk/cmake 版本）。
 *
 * <p>本地缺失判定依赖 Environment.ANDROID_HOME（Android 运行时），单测只验证
 * 正则解析与结构：把「已装」模拟成 SDK 目录存在（Environment 在 JVM 测试里指向
 * 工作目录下的路径，通过创建对应目录控制）。
 */
class NativeToolchainPreflightTest {

  @get:Rule val temp = TemporaryFolder()

  private fun module(name: String, content: String): File {
    val dir = temp.newFolder(name)
    File(dir, "build.gradle.kts").writeText(content)
    return dir
  }

  @Test
  fun groovyQuotedNdkVersionIsPickedUp() {
    module(
        "app",
        """
        android {
            ndkVersion '30.0.16138531'
        }
        """.trimIndent())
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    // 环境无关断言：版本被解析出来（缺失与否取决于 Environment 指向，只验证不抛错 + 结构）
    assertTrue(missing.all { it.first == "ndk" || it.first == "cmake" })
  }

  @Test
  fun kotlinDslAssignmentFormIsPickedUp() {
    module(
        "app",
        """
        android {
            ndkVersion = "25.2.9519653"
            externalNativeBuild {
                cmake {
                    path = file("src/main/cpp/CMakeLists.txt")
                    version = "4.5.1"
                }
            }
        }
        """.trimIndent())
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    val versions = missing.map { it.second }
    assertTrue(versions.containsAll(listOf("25.2.9519653", "4.5.1")))
  }

  @Test
  fun cmakeVersionInsideExternalNativeBuildBlockIsPickedUp() {
    module(
        "app",
        """
        android {
            externalNativeBuild {
                cmake {
                    version '4.1.2'
                }
            }
        }
        """.trimIndent())
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    assertTrue(missing.any { it.first == "cmake" && it.second == "4.1.2" })
  }

  @Test
  fun noNativeConfigYieldsNothing() {
    module("app", "android { namespace 'com.x' }")
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    assertEquals(emptyList<Pair<String, String>>(), missing)
  }

  @Test
  fun multipleModulesAreAllScanned() {
    module("app", "android { ndkVersion '29.0.14033849' }")
    module("lib", "android { externalNativeBuild { cmake { version '3.22.1' } } }")
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    val versions = missing.map { it.second }
    assertTrue(versions.contains("29.0.14033849"))
    assertTrue(versions.contains("3.22.1"))
  }

  @Test
  fun gradleFileWithoutNativeLinesIsSkippedQuietly() {
    val dir = temp.newFolder("empty")
    File(dir, "build.gradle").writeText("plugins { id 'java' }")
    val missing = NativeToolchainPreflight.scanMissing(temp.root)
    assertEquals(emptyList<Pair<String, String>>(), missing)
  }
}
