package org.appdevforall.codeonthego.plugins.manager.services

import java.io.File
import java.io.IOException

/**
 * 01 P1：`IdeProjectManipulationService` 的项目文件修改实现（纯 JVM，可单测）。
 *
 * <p>路径相对项目根解析（也接受位于项目根内的绝对路径），规范化后必须仍在项目根内，
 * 符号链接逃逸同样拒绝。返回 false 表示没有修改。
 */
internal object ProjectManipulationFiles {
  private val DEPENDENCIES_BLOCK = Regex("(?m)^[ \\t]*dependencies[ \\t]*\\{")
  private val RESOURCE_NAME = Regex("^[a-z][a-z0-9_]*$")

  /** 把依赖行插入 [buildFilePath] 的 `dependencies { ... }` 块；没有该块时在文件末尾追加一个。 */
  fun addDependency(
    projectRoot: File,
    dependencyString: String,
    buildFilePath: String,
  ): Boolean {
    val dependency = dependencyString.trim()
    if (dependency.isEmpty() || dependency.contains('\n') || dependency.contains('\r')) return false
    val file = resolveInside(projectRoot, buildFilePath) ?: return false
    if (!file.isFile) return false
    if (file.name != "build.gradle" && file.name != "build.gradle.kts") return false

    return try {
      val text = file.readText()
      // 已经包含同一条依赖：幂等返回 true，不重复写入。
      if (text.lineSequence().any { it.contains(dependency) }) return true
      val close = dependenciesBlockClose(text)
      val updated =
        if (close != null) {
          insertBeforeLine(text, close, dependency)
        } else {
          val separator = if (text.isEmpty() || text.endsWith("\n")) "" else "\n"
          "$text$separator\ndependencies {\n    $dependency\n}\n"
        }
      file.writeText(updated)
      true
    } catch (_: IOException) {
      false
    }
  }

  /** 把 `<string name="[name]">` 写入 app 模块的 `src/main/res/values/strings.xml`。 */
  fun addStringResource(
    projectRoot: File,
    name: String,
    value: String,
  ): Boolean {
    if (!RESOURCE_NAME.matches(name)) return false
    val valuesDir = findValuesDir(projectRoot) ?: return false
    val stringsFile = File(valuesDir, "strings.xml")
    val escapedValue = escapeXmlText(value)

    return try {
      if (!stringsFile.exists()) {
        valuesDir.mkdirs()
        stringsFile.writeText(
          "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<resources>\n" +
            "    <string name=\"$name\">$escapedValue</string>\n" +
            "</resources>\n",
        )
        return true
      }
      val text = stringsFile.readText()
      if (Regex("<string\\s+name\\s*=\\s*\"$name\"").containsMatchIn(text)) return false
      val close = text.lastIndexOf("</resources>")
      if (close < 0) return false
      stringsFile.writeText(insertBeforeLine(text, close, "<string name=\"$name\">$escapedValue</string>"))
      true
    } catch (_: IOException) {
      false
    }
  }

  /** 删除项目根内的普通文件（目录、越界路径、符号链接逃逸都返回 false）。 */
  fun deleteFile(
    projectRoot: File,
    path: String,
  ): Boolean {
    val file = resolveInside(projectRoot, path) ?: return false
    if (!file.exists() || !file.isFile) return false
    return try {
      file.delete()
    } catch (_: SecurityException) {
      false
    }
  }

  private fun resolveInside(
    projectRoot: File,
    path: String,
  ): File? {
    val trimmed = path.trim()
    if (trimmed.isEmpty() || trimmed.indexOf('\u0000') >= 0) return null
    return try {
      val root = projectRoot.canonicalFile
      val rootPath = root.toPath()
      val requested = File(trimmed)
      val candidate = if (requested.isAbsolute) requested else File(root, trimmed)
      val resolved = candidate.canonicalFile
      val resolvedPath = resolved.toPath()
      if (resolvedPath == rootPath || !resolvedPath.startsWith(rootPath)) null else resolved
    } catch (_: IOException) {
      null
    }
  }

  private fun findValuesDir(projectRoot: File): File? {
    val appRes = File(projectRoot, "app/src/main/res")
    if (appRes.isDirectory) return File(appRes, "values")
    val modules =
      projectRoot.listFiles { file ->
        file.isDirectory && file.name !in setOf("build", ".gradle", ".git", "gradle", "app")
      } ?: return null
    for (module in modules.sortedBy { it.name }) {
      val res = File(module, "src/main/res")
      if (res.isDirectory) return File(res, "values")
    }
    return null
  }

  /** 第一个 `dependencies {` 的配对 `}` 下标；跳过注释与字符串里的花括号。 */
  private fun dependenciesBlockClose(text: String): Int? {
    val match = DEPENDENCIES_BLOCK.find(text) ?: return null
    var i = text.indexOf('{', match.range.first)
    if (i < 0) return null
    var depth = 0
    while (i < text.length) {
      val c = text[i]
      when {
        c == '/' && text.getOrNull(i + 1) == '/' -> {
          val end = text.indexOf('\n', i)
          i = if (end < 0) text.length else end + 1
        }

        c == '/' && text.getOrNull(i + 1) == '*' -> {
          val end = text.indexOf("*/", i + 2)
          i = if (end < 0) text.length else end + 2
        }

        c == '"' -> {
          i = skipQuoted(text, i, "\"\"\"", '"')
        }

        c == '\'' -> {
          i = skipQuoted(text, i, null, '\'')
        }

        else -> {
          if (c == '{') depth++
          if (c == '}') {
            depth--
            if (depth == 0) return i
          }
          i++
        }
      }
    }
    return null
  }

  private fun skipQuoted(
    text: String,
    start: Int,
    triple: String?,
    quote: Char,
  ): Int {
    if (triple != null && text.startsWith(triple, start)) {
      val end = text.indexOf(triple, start + triple.length)
      return if (end < 0) text.length else end + triple.length
    }
    var i = start + 1
    while (i < text.length) {
      val c = text[i]
      if (c == '\\') {
        i += 2
        continue
      }
      if (c == quote) return i + 1
      if (c == '\n') return i
      i++
    }
    return i
  }

  /**
   * 在 [index] 所在行之前插入 `line`（带缩进）；[index] 前该行还有别的内容时改为直接换行插入。
   * 用于在 `dependencies { ... }` / `<resources>` 的结束行前加一行。
   */
  private fun insertBeforeLine(
    text: String,
    index: Int,
    line: String,
  ): String {
    val lineStart = text.lastIndexOf('\n', index).let { if (it < 0) 0 else it + 1 }
    val before = text.substring(lineStart, index)
    return if (before.isBlank()) {
      text.substring(0, lineStart) + before + "    " + line + "\n" + text.substring(lineStart)
    } else {
      text.substring(0, index) + "\n    " + line + "\n" + text.substring(index)
    }
  }

  private fun escapeXmlText(value: String): String =
    value
      .replace("&", "&amp;")
      .replace("<", "&lt;")
      .replace(">", "&gt;")
      .replace("\"", "&quot;")
      .replace("'", "&apos;")
}
