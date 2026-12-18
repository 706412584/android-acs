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

import com.tom.rv2ide.preferences.internal.BuildPreferences
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.JdkUtils
import java.io.File

/**
 * 为 Quick Build 编译 daemon 选一个 Java 21+ 的 `java` 可执行文件。
 *
 * <p>daemon 以 Java 21 构建（Kotlin 2.3.21 Build Tools API 需要），而 ACS 默认 JDK 是 17
 * （见 [Environment.init]）。解析顺序（设计 §4.4）：
 * 1. [BuildPreferences.javaHome] 指向的 JDK，若主版本 ≥ 21；
 * 2. `$PREFIX/lib/jvm` 下已安装的 JDK（[JdkUtils.findJavaInstallations]），取 ≥ 21 的第一个；
 * 3. [Environment.JAVA]，若其主版本 ≥ 21。
 *
 * <p>都没有时返回 null：调用方不启动 daemon，回退 Standard Run / 提示安装 JDK 21
 * （never-stale，不半启用）。
 */
object DaemonJdkResolver {

  const val MIN_JAVA_VERSION = 21

  /** 解析一个 ≥21 的 `java` 可执行文件，找不到返回 null。 */
  fun resolve(): File? {
    val preferredHome = runCatching { BuildPreferences.javaHome }.getOrDefault("")
    if (preferredHome.isNotBlank()) {
      val java = File(preferredHome, "bin/java")
      if (java.isFile && java.canExecute() && versionAtLeast(majorOf(javaVersionOf(java) ?: ""), MIN_JAVA_VERSION)) {
        return java
      }
    }

    val installations =
        runCatching { JdkUtils.findJavaInstallations() }.getOrDefault(emptyList())
    installations
        .filter { versionAtLeast(majorOf(it.javaVersion), MIN_JAVA_VERSION) }
        .map { File(it.javaHome, "bin/java") }
        .firstOrNull { it.isFile && it.canExecute() }
        ?.let { return it }

    val current = Environment.JAVA
    if (current != null && current.isFile && current.canExecute()) {
      if (versionAtLeast(majorOf(javaVersionOf(current) ?: ""), MIN_JAVA_VERSION)) {
        return current
      }
    }
    return null
  }

  /** 读取 `java -version` 输出里的 `version "X"`，解析失败返回 null。 */
  internal fun javaVersionOf(java: File): String? {
    return try {
      val process =
          ProcessBuilder(java.absolutePath, "-version")
              .redirectErrorStream(true)
              .start()
      val output = process.inputStream.bufferedReader().use { it.readText() }
      process.waitFor()
      Regex("version\\s+\"([^\"]+)\"").find(output)?.groupValues?.get(1)
    } catch (e: Exception) {
      null
    }
  }

  /** 把 `21.0.1` / `17` / `1.8.0_392` 这类版本串归一为主版本号。 */
  internal fun majorOf(version: String): Int {
    val cleaned = version.trim().removePrefix("jdk-").substringBefore('-').substringBefore('+')
    val parts = cleaned.split('.')
    return when {
      parts.isEmpty() -> 0
      parts[0] == "1" && parts.size > 1 -> parts[1].toIntOrNull() ?: 0
      else -> parts[0].toIntOrNull() ?: 0
    }
  }

  private fun versionAtLeast(
      major: Int,
      min: Int,
  ): Boolean = major >= min
}
