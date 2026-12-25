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
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

private const val GRADLE_USER_HOME_PATH = "GRADLE_USER_HOME"
private const val DEFAULT_WRAPPER_CACHE_PATH = "wrapper/dists"

/** Wrapper 缓存位置的四行配置，顺序与 Gradle 生成的文件一致。 */
private val wrapperCacheEntries =
    linkedMapOf(
        "distributionBase" to GRADLE_USER_HOME_PATH,
        "distributionPath" to DEFAULT_WRAPPER_CACHE_PATH,
        "zipStoreBase" to GRADLE_USER_HOME_PATH,
        "zipStorePath" to DEFAULT_WRAPPER_CACHE_PATH,
    )

private val wrapperCacheLine =
    Regex("^([ \\t]*)(distributionBase|distributionPath|zipStoreBase|zipStorePath)[ \\t]*[=:][ \\t]*(.*?)[ \\t]*$")

private val gradleLauncherJar = Regex("gradle-launcher-.*\\.jar")

/** 工程里 wrapper properties 的位置：扁平布局或 `android/` 子目录（Flutter 等跨平台工程）。 */
internal fun gradleWrapperPropertiesFile(projectDir: File): File? =
    listOf(
            File(projectDir, "gradle/wrapper/gradle-wrapper.properties"),
            File(projectDir, "android/gradle/wrapper/gradle-wrapper.properties"),
        )
        .firstOrNull { it.isFile }

/**
 * 把工程 wrapper 里 `PROJECT` 型缓存配置改回共享的 `GRADLE_USER_HOME/wrapper/dists`。
 *
 * <p>出现背景：如果 `gradle-wrapper.properties` 写成 `distributionBase=PROJECT` /
 * `zipStoreBase=PROJECT`（例如外部工具为绕过私有目录权限错误做的「临时修复」），
 * Gradle 只会在 `<工程>/build/gradle/wrapper/...` 下查找和下载，完全不会看
 * `$GRADLE_USER_HOME/wrapper/dists` 里已有的发行版，导致每个工程重复下载。
 *
 * <p>只改这四个 key：其余行（`distributionUrl`、`distributionSha256Sum`、注释、行尾）
 * 一字不动；找不到 `PROJECT` 时原样返回。返回新文本，不改文件。
 */
internal fun healProjectLocalWrapperCache(source: String): String {
  val distributionBase = wrapperPropertyValue(source, "distributionBase") ?: GRADLE_USER_HOME_PATH
  val zipStoreBase = wrapperPropertyValue(source, "zipStoreBase") ?: GRADLE_USER_HOME_PATH
  if (
      !distributionBase.equals("PROJECT", ignoreCase = true) &&
          !zipStoreBase.equals("PROJECT", ignoreCase = true)
  ) {
    return source
  }

  val eol = if (source.contains("\r\n")) "\r\n" else "\n"
  val lines = source.split("\n")
  val out = StringBuilder(source.length + 64)
  val seen = mutableSetOf<String>()

  for ((index, rawLine) in lines.withIndex()) {
    val hasCr = rawLine.endsWith("\r")
    val line = if (hasCr) rawLine.dropLast(1) else rawLine
    val match = wrapperCacheLine.find(line)
    if (match != null) {
      val key = match.groupValues[2]
      seen += key
      out.append(match.groupValues[1]).append(key).append('=').append(wrapperCacheEntries[key])
      if (hasCr) out.append('\r')
    } else {
      out.append(rawLine)
    }
    if (index < lines.lastIndex) out.append('\n')
  }

  if (seen.containsAll(wrapperCacheEntries.keys)) return out.toString()

  // 缺行的补在末尾，沿用文件行尾；其它行保持不变。
  if (out.isNotEmpty() && !out.endsWith("\n")) out.append(eol)
  for ((key, value) in wrapperCacheEntries) {
    if (key !in seen) out.append(key).append('=').append(value).append(eol)
  }
  return out.toString()
}

private fun wrapperPropertyValue(source: String, key: String): String? {
  val pattern =
      Regex("(?m)^[ \\t]*${Regex.escape(key)}[ \\t]*[=:][ \\t]*(.*?)[ \\t]*\\r?$")
  // 与 java.util.Properties 一致：同名 key 以最后一次出现为准。
  return pattern.findAll(source).lastOrNull()?.groupValues?.get(1)
}

/**
 * 在 `$GRADLE_USER_HOME/wrapper/dists` 里查找与工程 wrapper 同版本、可用的已解压发行版。
 *
 * <p>Gradle wrapper 的缓存目录名是 `gradle-<版本>-<bin|all>/<distributionUrl 的 MD5>`。
 * 即使 home 里已经有同版本发行版，只要工程换了镜像 URL（或之前是用另一个 URL 下载的），
 * hash 不同 wrapper 仍会判定「没有缓存」并重新下载一次。[ToolingApiServerImpl] 在初始化
 * 前用本函数按**版本 + 变体**找到已通过 wrapper 校验（存在 `.ok` 标记且 launcher jar 完整）
 * 的发行版后，直接 `GradleConnector.useInstallation` 复用它，既省下载也绕开 `.zip.lck`。
 *
 * <p>优先选当前 `distributionUrl` 对应的 hash 目录；其它 hash 目录按最近修改时间排序。
 * 只匹配 `gradle-<版本>-<bin|all>.zip` 形态，其它 URL 返回 null 交给 wrapper 原流程。
 */
internal fun findReusableWrapperDistribution(projectDir: File, gradleUserHome: File): File? {
  val propsFile = gradleWrapperPropertiesFile(projectDir) ?: return null

  val props = Properties()
  try {
    propsFile.inputStream().use { props.load(it) }
  } catch (_: IOException) {
    return null
  } catch (_: IllegalArgumentException) {
    return null
  }

  val distributionUrl = props.getProperty("distributionUrl")?.trim().orEmpty()
  if (distributionUrl.isEmpty()) return null

  val uri =
      try {
        URI(distributionUrl)
      } catch (_: Exception) {
        return null
      }
  val zipName = uri.path?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: return null
  if (!zipName.endsWith(".zip")) return null
  val distName = zipName.removeSuffix(".zip")
  val variantSeparator = distName.lastIndexOf('-')
  if (variantSeparator <= "gradle-".length || variantSeparator >= distName.lastIndex) return null
  val variant = distName.substring(variantSeparator + 1)
  if (variant != "bin" && variant != "all") return null
  val rootName = distName.substring(0, variantSeparator)
  if (!rootName.startsWith("gradle-")) return null

  val cacheDir = File(File(gradleUserHome, DEFAULT_WRAPPER_CACHE_PATH), distName)
  val hashDirs = cacheDir.listFiles { file -> file.isDirectory } ?: return null
  val preferredHash = wrapperUrlHash(uri)
  // 工程钉了 distributionSha256Sum 时只复用与当前 URL 同 hash 的目录：跨 URL 复用
  // 无法证明已解压目录就是被钉住校验的发行包（wrapper 对同 hash 缓存也只信 .ok）。
  val checksumPinned = props.getProperty("distributionSha256Sum")?.isNotBlank() == true
  val ordered =
      hashDirs.sortedWith(
          compareBy<File> { it.name != preferredHash }
              .thenByDescending { it.lastModified() }
              .thenBy { it.name }
      )
  for (hashDir in ordered) {
    if (checksumPinned && hashDir.name != preferredHash) continue
    if (!File(hashDir, "$zipName.ok").isFile) continue
    val roots = hashDir.listFiles { file -> file.isDirectory } ?: continue
    if (roots.size != 1) continue
    val root = roots[0]
    if (root.name != rootName) continue
    val launchers =
        File(root, "lib").listFiles { _, name -> gradleLauncherJar.matches(name) } ?: continue
    if (launchers.size != 1 || !launchers[0].isFile) continue
    return root
  }
  return null
}

/** 与 Gradle wrapper `PathAssembler` 相同的缓存 hash：safeUri 的 ASCII 串取 MD5 后转 36 进制。 */
private fun wrapperUrlHash(uri: URI): String? {
  return try {
    val safe =
        URI(
            uri.scheme,
            null,
            uri.host,
            uri.port,
            uri.path,
            uri.query,
            uri.fragment,
        )
    val digest = MessageDigest.getInstance("MD5").digest(safe.toASCIIString().toByteArray(Charsets.UTF_8))
    BigInteger(1, digest).toString(36)
  } catch (_: Exception) {
    null
  }
}

/** 与 Gradle `GradleUserHomeLookup` 同顺序：system property → 环境变量 → `~/.gradle`。 */
internal fun defaultGradleUserHome(): File {
  val property = System.getProperty("gradle.user.home")
  if (!property.isNullOrBlank()) return File(property)
  val env = System.getenv("GRADLE_USER_HOME")
  if (!env.isNullOrBlank()) return File(env)
  return File(System.getProperty("user.home") ?: "/", ".gradle")
}
