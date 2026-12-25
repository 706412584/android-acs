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

package com.tom.rv2ide.tooling.impl

import java.io.File
import java.nio.file.Path
import java.util.Properties
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Gradle wrapper 缓存位置修复与复用。
 *
 * <p>背景：外部工具把工程的 `gradle-wrapper.properties` 改成 `PROJECT` 后，Gradle 只在
 * `<工程>/build/gradle/wrapper/{dists,zips}` 下找缓存，完全绕开 `$GRADLE_USER_HOME`，
 * 导致每个工程重复下载。另外 wrapper 缓存目录名带 `distributionUrl` 的 MD5，同一版本
 * 换了镜像 URL 仍会重下；这里按版本复用已解压发行版来避免。
 */
class GradleWrapperCacheTest {

  @Test
  fun healsProjectBasedWrapperCachePreservingOtherLines() {
    val src =
        """
        distributionBase=PROJECT
        distributionPath=build/gradle/wrapper/dists
        distributionUrl=https\://mirrors.aliyun.com/macports/distfiles/gradle/gradle-9.8.2-bin.zip
        distributionSha256Sum=abc123
        zipStoreBase=PROJECT
        zipStorePath=build/gradle/wrapper/zips
        networkTimeout=10000
        """
            .trimIndent() + "\n"
    val expected =
        """
        distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        distributionUrl=https\://mirrors.aliyun.com/macports/distfiles/gradle/gradle-9.8.2-bin.zip
        distributionSha256Sum=abc123
        zipStoreBase=GRADLE_USER_HOME
        zipStorePath=wrapper/dists
        networkTimeout=10000
        """
            .trimIndent() + "\n"

    assertEquals(expected, healProjectLocalWrapperCache(src))
  }

  @Test
  fun healsWhenOnlyOneBaseIsProjectAndAppendsMissingKeys() {
    val src =
        """
        distributionBase=PROJECT
        distributionUrl=https\://example.com/gradle-9.8.2-bin.zip
        """
            .trimIndent() + "\n"
    val out = healProjectLocalWrapperCache(src)
    val props = Properties().apply { out.byteInputStream().use { load(it) } }

    assertEquals("GRADLE_USER_HOME", props.getProperty("distributionBase"))
    assertEquals("wrapper/dists", props.getProperty("distributionPath"))
    assertEquals("GRADLE_USER_HOME", props.getProperty("zipStoreBase"))
    assertEquals("wrapper/dists", props.getProperty("zipStorePath"))
    assertEquals("https://example.com/gradle-9.8.2-bin.zip", props.getProperty("distributionUrl"))
    assertTrue(out.contains("distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip"))
  }

  @Test
  fun healsZipStoreBaseProjectOnly() {
    val src =
        """
        distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        zipStoreBase=PROJECT
        zipStorePath=build/gradle/wrapper/zips
        distributionUrl=https\://example.com/gradle-9.8.2-bin.zip
        """
            .trimIndent()
    val out = healProjectLocalWrapperCache(src)
    assertTrue(out.contains("zipStoreBase=GRADLE_USER_HOME"))
    assertTrue(out.contains("zipStorePath=wrapper/dists"))
    assertFalse(out.contains("PROJECT"))
    assertFalse(out.contains("build/gradle/wrapper/zips"))
  }

  @Test
  fun leavesSharedWrapperUntouched() {
    val src =
        """
        distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        distributionUrl=https\://services.gradle.org/distributions/gradle-9.6.1-bin.zip
        zipStoreBase=GRADLE_USER_HOME
        zipStorePath=wrapper/dists
        """
            .trimIndent()
    assertEquals(src, healProjectLocalWrapperCache(src))
  }

  @Test
  fun leavesWrapperWithoutBaseKeysUntouched() {
    val src =
        """
        distributionPath=wrapper/dists
        distributionUrl=https\://example.com/gradle-9.8.2-bin.zip
        zipStorePath=wrapper/dists
        """
            .trimIndent()
    assertEquals(src, healProjectLocalWrapperCache(src))
  }

  @Test
  fun appendsMissingKeysWhenSourceHasNoTrailingNewline() {
    val out = healProjectLocalWrapperCache("distributionBase=PROJECT")
    val props = Properties().apply { out.byteInputStream().use { load(it) } }
    assertEquals("GRADLE_USER_HOME", props.getProperty("distributionBase"))
    assertEquals("wrapper/dists", props.getProperty("distributionPath"))
    assertEquals("GRADLE_USER_HOME", props.getProperty("zipStoreBase"))
    assertEquals("wrapper/dists", props.getProperty("zipStorePath"))
    assertTrue(out.endsWith("\n"))
  }

  @Test
  fun ignoresCommentedProjectSetting() {
    val src =
        """
        # distributionBase=PROJECT
        distributionBase=GRADLE_USER_HOME
        zipStoreBase=GRADLE_USER_HOME
        """
            .trimIndent()
    assertEquals(src, healProjectLocalWrapperCache(src))
  }

  @Test
  fun preservesCrlfWhenHealing() {
    val src =
        "distributionBase=PROJECT\r\n" +
            "distributionPath=build/gradle/wrapper/dists\r\n" +
            "zipStoreBase=PROJECT\r\n" +
            "zipStorePath=build/gradle/wrapper/zips\r\n" +
            "distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip\r\n"
    val out = healProjectLocalWrapperCache(src)
    assertEquals(
        "distributionBase=GRADLE_USER_HOME\r\n" +
            "distributionPath=wrapper/dists\r\n" +
            "zipStoreBase=GRADLE_USER_HOME\r\n" +
            "zipStorePath=wrapper/dists\r\n" +
            "distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip\r\n",
        out,
    )
  }

  @Test
  fun healIsIdempotent() {
    val src =
        "distributionBase=PROJECT\ndistributionPath=build/gradle/wrapper/dists\n" +
            "zipStoreBase=PROJECT\nzipStorePath=build/gradle/wrapper/zips\n"
    val once = healProjectLocalWrapperCache(src)
    assertEquals(once, healProjectLocalWrapperCache(once))
  }

  @Test
  fun healsDuplicateKeyWhenLastOneIsProject() {
    val src =
        """
        distributionBase=GRADLE_USER_HOME
        zipStoreBase=GRADLE_USER_HOME
        distributionBase=PROJECT
        zipStorePath=build/gradle/wrapper/zips
        distributionUrl=https\://example.com/gradle-9.8.2-bin.zip
        """
            .trimIndent()
    val out = healProjectLocalWrapperCache(src)
    val props = Properties().apply { out.byteInputStream().use { load(it) } }
    assertEquals("GRADLE_USER_HOME", props.getProperty("distributionBase"))
    assertEquals("GRADLE_USER_HOME", props.getProperty("zipStoreBase"))
    assertEquals("wrapper/dists", props.getProperty("zipStorePath"))
  }

  @Test
  fun healsAndReusesDistributionInAndroidSubdirectoryLayout(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    val wrapperFile = File(project, "android/gradle/wrapper/gradle-wrapper.properties")
    wrapperFile.parentFile.mkdirs()
    wrapperFile.writeText(
        "distributionBase=PROJECT\ndistributionPath=build/gradle/wrapper/dists\n" +
            "zipStoreBase=PROJECT\nzipStorePath=build/gradle/wrapper/zips\n" +
            "distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip\n"
    )
    val cached = cacheDistribution(home, "gradle-9.8.2-bin", "old-hash")

    wrapperFile.writeText(healProjectLocalWrapperCache(wrapperFile.readText()))

    assertFalse(wrapperFile.readText().contains("PROJECT"))
    assertEquals(cached.absolutePath, findReusableWrapperDistribution(project, home)?.absolutePath)
  }

  @Test
  fun findsReusableDistributionDespiteDifferentUrlHash(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(
        project,
        "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n" +
            "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n" +
            "distributionUrl=https\\://mirrors.aliyun.com/macports/distfiles/gradle/gradle-9.8.2-bin.zip\n",
    )
    val cached = cacheDistribution(home, "gradle-9.8.2-bin", "some-old-hash")

    val found = findReusableWrapperDistribution(project, home)

    assertEquals(cached.absolutePath, found?.absolutePath)
  }

  @Test
  fun prefersCurrentUrlHashDirectory(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(
        project,
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.6.1-bin.zip\n",
    )
    // 已知 URL 的 wrapper 缓存 hash（PathAssembler 的 MD5/base36）。
    val exact = cacheDistribution(home, "gradle-9.6.1-bin", "4ticwg1pgcbps2hj28r8so764")
    cacheDistribution(home, "gradle-9.6.1-bin", "other-hash")

    val found = findReusableWrapperDistribution(project, home)

    assertEquals(exact.absolutePath, found?.absolutePath)
  }

  @Test
  fun selectsRequestedVersionAmongMultipleCachedVersions(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(project, "distributionUrl=https\\://example.com/gradle-8.9-bin.zip\n")
    cacheDistribution(home, "gradle-9.6.1-bin", "hash-961")
    val cached89 = cacheDistribution(home, "gradle-8.9-bin", "hash-89")

    assertEquals(cached89.absolutePath, findReusableWrapperDistribution(project, home)?.absolutePath)
  }

  @Test
  fun ignoresIncompleteDistribution(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(project, "distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip\n")

    cacheDistribution(home, "gradle-9.8.2-bin", "no-ok", withOk = false)
    assertNull(findReusableWrapperDistribution(project, home))

    cacheDistribution(home, "gradle-9.8.2-bin", "no-launcher", withLauncher = false)
    assertNull(findReusableWrapperDistribution(project, home))

    cacheDistribution(home, "gradle-9.8.2-bin", "wrong-root", rootName = "gradle-9.8.1")
    assertNull(findReusableWrapperDistribution(project, home))
  }

  @Test
  fun doesNotReuseBinForAllVariant(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(project, "distributionUrl=https\\://example.com/gradle-9.8.2-all.zip\n")
    cacheDistribution(home, "gradle-9.8.2-bin", "hash-bin")
    assertNull(findReusableWrapperDistribution(project, home))

    val all = cacheDistribution(home, "gradle-9.8.2-all", "hash-all")
    assertEquals(all.absolutePath, findReusableWrapperDistribution(project, home)?.absolutePath)
  }

  @Test
  fun ignoresUnsupportedDistributionUrlShape(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(project, "distributionUrl=https\\://example.com/custom-gradle.zip\n")
    cacheDistribution(home, "custom-gradle", "hash")
    assertNull(findReusableWrapperDistribution(project, home))
    assertNull(findReusableWrapperDistribution(temp.resolve("missing").toFile(), home))
  }

  @Test
  fun reusesCachedDistributionForUrlWithQuery(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(
        project,
        "distributionUrl=https\\://example.com/gradle-9.8.2-bin.zip?token=abc\n",
    )
    val cached = cacheDistribution(home, "gradle-9.8.2-bin", "query-hash")
    assertEquals(cached.absolutePath, findReusableWrapperDistribution(project, home)?.absolutePath)
  }

  @Test
  fun shaPinnedWrapperReusesOnlyMatchingUrlHash(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    writeWrapper(
        project,
        "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.6.1-bin.zip\n" +
            "distributionSha256Sum=9c0f7faeeb306cb14e4279a3e084ca6b596894089a0638e68a07c945a32c9e14\n",
    )
    cacheDistribution(home, "gradle-9.6.1-bin", "other-hash")
    assertNull(findReusableWrapperDistribution(project, home), "不同 URL hash 不能跨用已钉哈希的缓存")

    val exact = cacheDistribution(home, "gradle-9.6.1-bin", "4ticwg1pgcbps2hj28r8so764")
    assertEquals(exact.absolutePath, findReusableWrapperDistribution(project, home)?.absolutePath)
  }

  @Test
  fun defaultGradleUserHomePrefersGradleUserHomeProperty(@TempDir temp: Path) {
    val previous = System.getProperty("gradle.user.home")
    val expected = temp.resolve("custom-home").toFile()
    try {
      System.setProperty("gradle.user.home", expected.absolutePath)
      assertEquals(expected.absolutePath, defaultGradleUserHome().absolutePath)
    } finally {
      if (previous == null) System.clearProperty("gradle.user.home")
      else System.setProperty("gradle.user.home", previous)
    }
  }

  @Test
  fun healedProjectCanReuseHomeCache(@TempDir temp: Path) {
    val project = temp.resolve("project").toFile()
    val home = temp.resolve("gradle-home").toFile()
    val wrapperFile = File(project, "gradle/wrapper/gradle-wrapper.properties")
    writeWrapper(
        project,
        "distributionBase=PROJECT\ndistributionPath=build/gradle/wrapper/dists\n" +
            "zipStoreBase=PROJECT\nzipStorePath=build/gradle/wrapper/zips\n" +
            "distributionUrl=https\\://mirrors.aliyun.com/macports/distfiles/gradle/gradle-9.8.2-bin.zip\n",
    )
    val cached = cacheDistribution(home, "gradle-9.8.2-bin", "hash-from-old-url")

    val healed = healProjectLocalWrapperCache(wrapperFile.readText())
    wrapperFile.writeText(healed)
    val found = findReusableWrapperDistribution(project, home)

    assertNotNull(found)
    assertEquals(cached.absolutePath, found?.absolutePath)
    assertFalse(wrapperFile.readText().contains("PROJECT"))
  }

  private fun writeWrapper(project: File, text: String) {
    val file = File(project, "gradle/wrapper/gradle-wrapper.properties")
    file.parentFile.mkdirs()
    file.writeText(text)
  }

  private fun cacheDistribution(
      home: File,
      distName: String,
      hash: String,
      withOk: Boolean = true,
      withLauncher: Boolean = true,
      rootName: String = distName.substringBeforeLast('-'),
  ): File {
    val hashDir = File(home, "wrapper/dists/$distName/$hash")
    hashDir.mkdirs()
    if (withOk) File(hashDir, "$distName.zip.ok").writeText("")
    val root = File(hashDir, rootName)
    root.mkdirs()
    if (withLauncher) {
      val lib = File(root, "lib")
      lib.mkdirs()
      File(lib, "gradle-launcher-${rootName.removePrefix("gradle-")}.jar").writeText("")
    }
    return root
  }
}
