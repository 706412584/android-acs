/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

import java.io.File
import java.io.IOException
import java.text.Normalizer

/**
 * 深链通配项目名：表示“当前打开的那个项目”。仅用于手写链接，构建链接时永不写出。
 * 放在 `core/common` 以便 [ProjectValidations] 与 app 侧的 `DeepLinkRequest` 共用同一常量。
 */
const val DEEP_LINK_WILDCARD_PROJECT = "<*>"

/** 可读、可见的目录（非隐藏、不以 `.` 开头）。 */
fun File.isProjectCandidateDir(): Boolean =
    isDirectory && canRead() && !name.startsWith(".") && !isHidden

/**
 * [lookupValidProjectByName] 的结果。把“没有这个项目”与“无法确定是否存在”分开：
 * 前者是确定结论，调用方可以记住；后者不说明任何问题，必须保持所有判断不变。
 */
sealed interface ProjectNameLookup {
  data class Found(val dir: File) : ProjectNameLookup

  /** 项目根目录下不存在该名字的项目。 */
  data object NotFound : ProjectNameLookup

  /** 非“不存在”的文件系统错误（如权限变更后的 EACCES、外部存储的 EIO）导致无法得出答案。 */
  data class Unverifiable(val cause: IOException) : ProjectNameLookup
}

/**
 * 直接把 [name] 解析为 `[projectsRoot]/[name]` 并只校验这一个目录——面向已知项目名
 * （如深链）的 O(1) 查找，无需扫描整个 projectsRoot。
 *
 * <p>[name] 来自攻击者可控制的 URL 段，因此经 [ContainedPathResolver] 解析而不是裸
 * `File(projectsRoot, name)` 拼接（`../` 等会逃出 projectsRoot）。
 *
 * <p>按 NFC/NFD 两种归一化形式查找：网页工具生成的链接通常是 NFC，而从 macOS 克隆来的项目目录
 * 可能是 NFD，二者看起来相同但码点不同。
 */
fun lookupValidProjectByName(projectsRoot: File, name: String): ProjectNameLookup {
  // 项目名永远是单个路径段。resolveWithinDirectory 的词法检查只拒绝 ".."/前导分隔符，
  // 因此这里额外拒绝 "."（否则会解析到 projectsRoot 自身）与内嵌分隔符。
  if (name.isEmpty() || name == "." || name.contains("/") || name.contains("\\")) {
    return ProjectNameLookup.NotFound
  }
  if (!projectsRoot.isProjectCandidateDir()) return ProjectNameLookup.NotFound

  val candidateNames =
      linkedSetOf(
          name,
          Normalizer.normalize(name, Normalizer.Form.NFC),
          Normalizer.normalize(name, Normalizer.Form.NFD),
      )
  // 记住 IO 失败而不是立刻返回：后续候选形式仍可能成功，确定的 Found 必须优先于早先的瞬时失败。
  var unverifiable: IOException? = null
  val resolver = ContainedPathResolver(projectsRoot)
  for (candidateName in candidateNames) {
    when (val resolution = resolver.resolve(candidateName)) {
      is ContainedPathResolver.Resolution.Contained -> {
        val candidate = resolution.file
        if (candidate.isProjectCandidateDir() && isValidProjectDirectory(candidate)) {
          return ProjectNameLookup.Found(candidate)
        }
      }

      is ContainedPathResolver.Resolution.Unverifiable -> {
        unverifiable = resolution.cause
      }

      // 穿越尝试是确定的“不是这个项目”，不是未知。
      is ContainedPathResolver.Resolution.Rejected -> Unit
    }
  }
  return unverifiable?.let(ProjectNameLookup::Unverifiable) ?: ProjectNameLookup.NotFound
}

/**
 * 两个名字是否指向同一项目，容忍 NFC/NFD 码点差异（与 [lookupValidProjectByName] 的查找规则一致）。
 */
fun projectNamesMatch(a: String, b: String): Boolean {
  if (a == b) return true
  return Normalizer.normalize(a, Normalizer.Form.NFC) ==
      Normalizer.normalize(b, Normalizer.Form.NFC)
}

/**
 * [openProjectPath] 是否是名为 [projectName] 的深链会解析到的项目。
 *
 * <p>只比较叶名不够：深链只能解析到 `<projectsRoot>/<name>`，但项目可以从任意位置打开
 * （文件选择器、最近项目、克隆目的地）。当打开的是 `/storage/emulated/0/Download/work/MyApp`
 * 而磁盘上另有一个 `<projectsRoot>/MyApp` 时，仅比叶名会误判为同一项目，链接的文件路径就会
 * 打开错误项目里的文件。因此父目录也必须匹配。
 *
 * <p>[DEEP_LINK_WILDCARD_PROJECT] 指向当前打开的项目，只要确实有项目打开。
 *
 * <p>比较 canonical path（两侧都可能通过符号链接到达同一目录）；canonical 失败时退回绝对路径。
 */
fun isDeepLinkTargetOfOpenProject(
    openProjectPath: String,
    projectName: String,
    projectsRoot: File,
): Boolean {
  // 通配符命名任意位置的当前项目，没有父目录可比。刻意放在这里而不是
  // deepLinkTargetOfOpenProjectWithoutIo：CreateLinkAction 传入真实项目名，
  // 字面叫 "<*>" 的目录不能因此被当作可链接。
  if (projectName == DEEP_LINK_WILDCARD_PROJECT) return openProjectPath.isNotBlank()

  deepLinkTargetOfOpenProjectWithoutIo(openProjectPath, projectName, projectsRoot)?.let { return it }

  // 逐侧 canonicalOrAbsolute，与严格可空版本不同：一侧 canonical 失败时仍可拿它的绝对路径
  // 与另一侧 canonical 比较（例如 /sdcard/... 与 /storage/emulated/0/...）。此函数供必须立即
  // 给出答案的调用方；会缓存答案的调用方应使用严格版本。
  val parent = File(openProjectPath).parentFile ?: return false
  return canonicalOrAbsolute(parent) == canonicalOrAbsolute(projectsRoot)
}

/**
 * [isDeepLinkTargetOfOpenProject] 的严格可空版本，把“无法判断”与“否”分开，供会缓存答案的
 * 调用方（如 CreateLinkAction）使用。
 */
fun deepLinkTargetOfOpenProjectOrNull(
    openProjectPath: String,
    projectName: String,
    projectsRoot: File,
): Boolean? {
  deepLinkTargetOfOpenProjectWithoutIo(openProjectPath, projectName, projectsRoot)?.let { return it }

  // 快捷路径在没有父目录时返回 false 而非 null，走到这里说明父目录一定存在。
  val parent = File(openProjectPath).parentFile ?: return false
  val parentPath = runCatching { parent.canonicalPath }.getOrNull() ?: return null
  val rootPath = runCatching { projectsRoot.canonicalPath }.getOrNull() ?: return null
  return parentPath == rootPath
}

/**
 * [isDeepLinkTargetOfOpenProject] 中无需任何文件系统调用即可判定的部分，供不允许在主线程做 I/O
 * 的调用方使用：`null` 表示“只有 canonical 化才能判断”，调用方需转到后台线程完成剩余判断。
 */
fun deepLinkTargetOfOpenProjectWithoutIo(
    openProjectPath: String,
    projectName: String,
    projectsRoot: File,
): Boolean? {
  if (openProjectPath.isBlank()) return false
  val open = File(openProjectPath)
  if (!projectNamesMatch(open.name, projectName)) return false
  val parent = open.parentFile ?: return false

  // 路径字符串相等即同一目录，无需 canonical 化。通过项目列表或深链打开的项目都走这里。
  if (parent.absolutePath == projectsRoot.absolutePath) return true

  // 文本不同，任一侧可能有符号链接指向同一目录——只有 canonicalPath 能判断。
  return null
}

private fun canonicalOrAbsolute(file: File): String =
    runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

/**
 * 判断目录是否是有效工程。
 *
 * <p>判据必须与项目列表（`MainFragment.isValidAndroidProject`）保持完全一致，否则深链会误报
 * 工程不存在。包含 ACS 支持的各类工程：
 * - 插件工程（`libs/plugin-api.jar` + `build.gradle.kts`）
 * - ESP32（`platformio.ini`）/ STM32（非空 `ld/` 目录）纯 C 工程
 * - 跨平台工程（Flutter / RN / CMP）：`android/build.gradle(.kts)` 壳存在
 * - Gradle 工程：`gradle/wrapper/gradle-wrapper.properties` + 根 `build.gradle(.kts)`
 */
fun isValidProjectDirectory(selectedDir: File): Boolean {
  if (!selectedDir.isDirectory) return false

  if (isPluginProject(selectedDir)) return true

  // 单片机固件工程（ESP32/STM32）：纯 C 工程，无任何 Gradle 结构。
  if (File(selectedDir, "platformio.ini").exists()) return true
  val ldDir = File(selectedDir, "ld")
  if (ldDir.isDirectory && ldDir.listFiles()?.isNotEmpty() == true) return true

  // 跨平台工程的 Gradle 结构在 android/ 子目录。
  if (File(selectedDir, "android/build.gradle").exists() ||
      File(selectedDir, "android/build.gradle.kts").exists()) {
    return true
  }

  val gradleWrapper = File(selectedDir, "gradle/wrapper/gradle-wrapper.properties")
  if (!gradleWrapper.exists()) return false

  return File(selectedDir, "build.gradle").exists() ||
      File(selectedDir, "build.gradle.kts").exists()
}

/** 插件工程结构（与 CoGo 兼容）。 */
private fun isPluginProject(dir: File): Boolean =
    File(dir, "libs/plugin-api.jar").exists() && File(dir, "build.gradle.kts").exists()
