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

package com.tom.rv2ide.deeplink

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import com.tom.rv2ide.utils.ContainedPathResolver
import com.tom.rv2ide.utils.DEEP_LINK_WILDCARD_PROJECT
import java.net.URLDecoder
import kotlinx.parcelize.Parcelize

/**
 * 随 [DeepLinkRequest] 或 [DeepLinkOpenRequest] 传递的文件打开请求：可选 1-based 行列。
 *
 * <p>[lineRaw]/[columnRaw] 保留原始字符串而不是解析后的 [Int]，以便区分“URL 中无该段”（null）
 * 与“有该段但不是合法正整数”（非 null，`toIntOrNull` 失败或 <= 0）：后者必须提示用户，前者不提示。
 *
 * <p>[viaWildcard] 记录链接使用通配项目名（[DeepLinkRequest.WILDCARD_PROJECT]）命名项目。
 * 请求可能先挂在 intent 上、同步完成后再应用；届时链接本身已不在，通配符找不到文件时应说明
 * 搜索的是哪个项目。
 */
@Parcelize
data class PendingFileRequest(
    val filePath: String,
    val lineRaw: String?,
    val columnRaw: String?,
    val viaWildcard: Boolean = false,
) : Parcelable {
  companion object {
    const val EXTRA_KEY = "com.tom.rv2ide.PENDING_FILE_REQUEST"
  }
}

/**
 * 解析后（尚未解析到磁盘路径）的深链请求：
 *
 * `https://android-acs.dev/device/open/project/{projectName}[/file/{filename}[/line/{n}[/column/{n}]]]`
 * （`www.android-acs.dev` 同义，见 [HOSTS]）；另支持自定义 scheme 回退
 * `acs://open/project/...`（见 [CUSTOM_SCHEME] / [CUSTOM_HOST]）。
 *
 * <p>`{projectName}` 可以是通配符 [WILDCARD_PROJECT]（`<*>`，链接中写作 `%3C%2A%3E`），表示
 * “当前在编辑器中打开的项目”。它只能手写——[buildUrl] 永不生成通配符——用于无法知道学习者
 * 项目名的课程内容等场景。其他 `<...>` 形状的名字保留给未来选择器：[parseUrl] 拒绝、
 * [isLinkableProjectName] 拒绝，避免未来选择器与真实项目名冲突。
 */
@Parcelize
data class DeepLinkRequest(
    val projectName: String,
    val fileRequest: PendingFileRequest? = null,
) : Parcelable {
  /** 是否通过 [WILDCARD_PROJECT] 命名当前打开的项目。 */
  val isCurrentProject: Boolean
    get() = projectName == WILDCARD_PROJECT

  companion object {
    const val EXTRA_KEY = "com.tom.rv2ide.DEEP_LINK_REQUEST"

    /** 跨 Activity 传递的上一个项目路径（用于区分真正切换与同项目）。 */
    const val EXTRA_PREVIOUS_PROJECT_PATH = "com.tom.rv2ide.PREVIOUS_PROJECT_PATH"

    /** 编辑器回退到 MainActivity 时标记“这是回传而非新点击”。 */
    const val EXTRA_REFORWARDED_DEEP_LINK = "com.tom.rv2ide.REFORWARDED_DEEP_LINK"

    /** 表示“当前打开的项目”的项目段；URL 中编码为 `%3C%2A%3E`，解析后与常量比较。 */
    const val WILDCARD_PROJECT = DEEP_LINK_WILDCARD_PROJECT

    private fun isSelectorShaped(name: String): Boolean =
        name.length >= 2 && name.startsWith('<') && name.endsWith('>')

    const val SCHEME = "https"

    /** [buildUrl] 写出的规范 host（`www.` 同义）。 */
    const val CANONICAL_HOST = "android-acs.dev"

    /**
     * 接受的 HTTPS host 集合，与 AndroidManifest 中 DeepLinkActivity 的 `<data>` 一一对应。
     * 两者的一致性由 `DeepLinkManifestPrefixTest` 绑定。
     */
    val HOSTS: Set<String> = setOf(CANONICAL_HOST, "www.$CANONICAL_HOST")

    /** 自定义 scheme 回退（无需域名验证；`acs://open/project/...`）。 */
    const val CUSTOM_SCHEME = "acs"

    /** 自定义 scheme 中承载 `open` 段的 authority（`acs://open/project/...` 的 host）。 */
    const val CUSTOM_HOST = "open"

    /**
     * 自定义 scheme 下 `acs://open/project/...` 在 Android Uri 语义中 host=`open`、
     * path=`/project/...`，因此 Manifest 的 pathPrefix 用本常量。
     */
    const val CUSTOM_HOST_PATH_PREFIX = "/project/"

    private const val SEGMENT_PROJECT = "project"
    private const val SEGMENT_FILE = "file"
    private const val SEGMENT_LINE = "line"
    private const val SEGMENT_COLUMN = "column"

    /**
     * 所有 HTTPS 链接的固定前缀段；[PATH_PREFIX] 由它派生，保证 `project` 字面量只写一处。
     * 它同时出现在 `AndroidManifest.xml` 的 `android:pathPrefix` 中，两者必须一致。
     */
    val PATH_SEGMENTS: List<String> = listOf("device", "open", SEGMENT_PROJECT)
    val PATH_PREFIX: String = PATH_SEGMENTS.joinToString(separator = "/", prefix = "/", postfix = "/")

    /** 自定义 scheme 的逻辑路径前缀段（`acs://open/project/...` → `/open/project/...`）。 */
    val CUSTOM_PATH_SEGMENTS: List<String> = listOf("open", SEGMENT_PROJECT)
    val CUSTOM_PATH_PREFIX: String =
        CUSTOM_PATH_SEGMENTS.joinToString(separator = "/", prefix = "/", postfix = "/")

    /**
     * 整条路径的长度上限（解析后会被 Parcel 化）。
     *
     * <p>按 Binder 预算设计：`ConsumedRequests.MAX_REMEMBERED`（32）条 × 3 个集合 × UTF-16
     * × 512 ≈ 96KB，远低于 ~1MB 事务上限；同时远大于任何真实项目路径（Linux 单名上限 255 字节）。
     */
    const val MAX_LINK_PATH_LENGTH = 512

    private fun List<String>.indexOfFrom(from: Int, segment: String): Int {
      for (i in from until size) {
        if (this[i] == segment) return i
      }
      return -1
    }

    /**
     * 从 `this[startIdx until endIdx]` 末尾剥掉 `keyword`/value 对，或剥掉末尾悬空的裸 `keyword`
     * （如 `.../column` 后面没有值）。返回（原始值，新 endIdx）；未找到时返回 `null to endIdx`，
     * 悬空时返回 `"" to 新 endIdx`。
     */
    private fun List<String>.peelTrailingKeyword(
        startIdx: Int,
        endIdx: Int,
        keyword: String,
    ): Pair<String?, Int> {
      val pairIdx = (endIdx - 2).takeIf { it >= startIdx && this[it] == keyword }
      if (pairIdx != null) {
        return this[pairIdx + 1] to pairIdx
      }
      val danglingIdx = (endIdx - 1).takeIf { it >= startIdx && this[it] == keyword }
      if (danglingIdx != null) {
        return "" to danglingIdx
      }
      return null to endIdx
    }

    /**
     * 解析 [Uri] 形式的深链。`DeepLinkActivity` 是 `exported=true`（App Links 要求），
     * 其 `<intent-filter>` 只约束隐式 Intent；同装应用可用显式 Intent 携带任意 Uri 直接启动。
     * 因此这里重新校验 scheme/host/path 前缀，不信任 Manifest。
     */
    fun parse(uri: Uri?): DeepLinkRequest? = parseUrl(uri?.toString())

    /**
     * 纯 JVM 可测的字符串解析入口；[parse] 也委托到这里，保证生产与单测走同一路径。
     * 返回 null 表示不是本应用理解的深链（或结构非法），而非缺少可选部分。
     */
    fun parseUrl(url: String?): DeepLinkRequest? {
      if (url == null) return null
      val colon = url.indexOf(':')
      if (colon <= 0) return null
      val scheme = url.substring(0, colon)
      var rest = url.substring(colon + 1)
      val cut = rest.indexOfFirst { it == '?' || it == '#' }
      if (cut >= 0) rest = rest.substring(0, cut)

      val host: String
      val path: String
      if (rest.startsWith("//")) {
        val after = rest.substring(2)
        val slash = after.indexOf('/')
        if (slash < 0) {
          host = after
          path = ""
        } else {
          host = after.substring(0, slash)
          path = after.substring(slash)
        }
      } else {
        host = ""
        path = rest
      }

      val logicalPath =
          when {
            scheme.equals(SCHEME, ignoreCase = true) -> {
              if (HOSTS.none { it.equals(host, ignoreCase = true) }) return null
              if (!path.startsWith(PATH_PREFIX)) return null
              path
            }
            scheme.equals(CUSTOM_SCHEME, ignoreCase = true) -> {
              when {
                host.equals(CUSTOM_HOST, ignoreCase = true) -> {
                  if (!path.startsWith(CUSTOM_HOST_PATH_PREFIX)) return null
                  "/$CUSTOM_HOST$path"
                }
                host.isEmpty() && path.startsWith(CUSTOM_PATH_PREFIX) -> path
                else -> return null
              }
            }
            else -> return null
          }

      // Uri.pathSegments 会静默丢弃空段，导致 ".../project//file/Main.kt" 被解析成名为 "file"
      // 的项目；直接拒绝含 "//" 的畸形链接。
      if (logicalPath.contains("//")) return null
      if (logicalPath.length > MAX_LINK_PATH_LENGTH) return null

      val segments = ArrayList<String>()
      for (raw in logicalPath.split('/')) {
        if (raw.isEmpty()) continue
        val decoded = percentDecode(raw) ?: return null
        segments.add(decoded)
      }

      val projectIdx = segments.indexOfFrom(0, SEGMENT_PROJECT)
      if (projectIdx < 0 || projectIdx + 1 >= segments.size) {
        return null
      }
      val projectName = segments[projectIdx + 1]

      // 形如选择器但不是本版本已知的，直接拒绝，避免报成 `No project named "<x>"`。
      if (isSelectorShaped(projectName) && projectName != WILDCARD_PROJECT) {
        return null
      }

      val fileIdx = segments.indexOfFrom(projectIdx + 2, SEGMENT_FILE)
      val fileRequest =
          fileIdx.takeIf { it >= 0 }?.let { fIdx ->
            val startIdx = fIdx + 1
            if (startIdx >= segments.size) {
              return@let null
            }

            // line/column 是尾部修饰，从路径末尾向前剥离（先 column 再 line），而不是查关键字
            // 首次出现，避免文件路径中名为 "line"/"column" 的目录被误读为元数据。
            var endIdx = segments.size
            val (columnRaw, endIdxAfterColumn) =
                segments.peelTrailingKeyword(startIdx, endIdx, SEGMENT_COLUMN)
            endIdx = endIdxAfterColumn
            val (lineRaw, endIdxAfterLine) =
                segments.peelTrailingKeyword(startIdx, endIdx, SEGMENT_LINE)
            endIdx = endIdxAfterLine

            val filePath = segments.subList(startIdx, endIdx).joinToString("/")
            // `.../file/line/5` 剥完什么都不剩：链接没有命名文件，退化为纯项目链接，行列一并丢弃。
            if (filePath.isEmpty()) {
              null
            } else {
              PendingFileRequest(
                  filePath = filePath,
                  lineRaw = lineRaw,
                  columnRaw = columnRaw,
                  viaWildcard = projectName == WILDCARD_PROJECT,
              )
            }
          }

      return DeepLinkRequest(projectName = projectName, fileRequest = fileRequest)
    }

    /**
     * 链接能否命名 [projectName]：项目名是单个路径段（projectsRoot 的直系子目录），
     * 拒绝空、`.`/`..`/隐藏名（以 `.` 开头）、分隔符、以及 `<...>` 形状（含 [WILDCARD_PROJECT]）。
     * 公开以便 UI 复用同一规则决定是否提供“创建链接”。
     */
    fun isLinkableProjectName(projectName: String): Boolean =
        projectName.isNotEmpty() &&
            !isSelectorShaped(projectName) &&
            !projectName.startsWith('.') &&
            !projectName.contains('/') &&
            !projectName.contains('\\')

    /**
     * [parseUrl] 的逆操作：生成规范 HTTPS URL。
     *
     * <p>[line] 与 [column] 是 **1-based**（与 URL 方案一致），编辑器内部 0-based，
     * 读取侧会再减 1；持有光标的调用方传 `cursor.leftLine + 1`。
     *
     * <p>拒绝任何 [parseUrl] 会拒绝或回读为不同内容的参数；最后从生成的字符串重新解析做往返
     * 自校验，保证输出绝不会被误读为别的项目/文件/行/列。
     */
    fun buildUrl(
        projectName: String,
        filePath: String? = null,
        line: Int? = null,
        column: Int? = null,
    ): String? {
      if (!isLinkableProjectName(projectName)) {
        return null
      }
      if (filePath == null && (line != null || column != null)) {
        return null
      }
      if (column != null && line == null) {
        return null
      }
      if ((line != null && line <= 0) || (column != null && column <= 0)) {
        return null
      }

      val sb = StringBuilder()
      sb.append(SCHEME).append("://").append(CANONICAL_HOST)
      PATH_SEGMENTS.forEach { sb.append('/').append(it) }
      sb.append('/').append(percentEncode(projectName))

      if (filePath != null) {
        // 与读取侧共用同一词法规则：按 '/' 与 '\' 切分并拒绝前导分隔符。
        if (ContainedPathResolver.isLexicallyRejected(filePath)) {
          return null
        }

        val segments = filePath.split('/')
        // 空段会写出 "//"（parse 拒绝）；"." 段归一化到 base 自身（resolveWithinDirectory 拒绝）。
        // 其他点开头文件名（如 .gitignore）允许——隐藏文件合法，隐藏项目目录才非法。
        // 同时检查解码后的形式：名为 "%2e%2e" 的目录经编码后是 "%252e%252e"，能被中间方
        // 解码一次并折叠点段，导致链接在传输中被改写。
        if (segments.any {
          it.isEmpty() || it == "." || percentDecodeLenient(it) == "." || percentDecodeLenient(it) == ".."
        }) {
          return null
        }

        // 读取侧 base.resolve() 无法接受的字符（如 NUL/控制字符）：编码后能往返，但解析时被拒绝，
        // 链接打不开。不能直接用 Paths.get 判断：宿主 JVM（Windows）会因 '?' 等合法 Android 文件名
        // 字符拒绝，导致单测/桌面校验误判。
        if (filePath.any { it.code < 0x20 }) {
          return null
        }

        sb.append('/').append(SEGMENT_FILE)
        // 逐段追加，保持 '/' 可读分隔符；整段编码会把 '/' 编成 %2F，不可读。
        segments.forEach { sb.append('/').append(percentEncode(it)) }

        // line/column 总是成对写出完整 keyword/value，避免文件路径本身末尾形似 line/column 时
        // 被 peelTrailingKeyword 误剥。
        line?.let { sb.append('/').append(SEGMENT_LINE).append('/').append(it) }
        column?.let { sb.append('/').append(SEGMENT_COLUMN).append('/').append(it) }
      }

      val url = sb.toString()

      // 从字符串重新解析（而不是检查 Builder 对象）：上剪贴板、经 Uri.parse 回来的正是这个字符串。
      val parsed = parseUrl(url) ?: return null
      if (parsed.projectName != projectName ||
          parsed.fileRequest?.filePath != filePath ||
          parsed.fileRequest?.lineRaw != line?.toString() ||
          parsed.fileRequest?.columnRaw != column?.toString()) {
        return null
      }
      return url
    }

    private const val HEX = "0123456789ABCDEF"

    /** 与 Android `Uri.encode` 一致的路径段百分号编码（保留 unreserved 字符）。 */
    private fun percentEncode(value: String): String {
      val bytes = value.toByteArray(Charsets.UTF_8)
      val sb = StringBuilder(bytes.size * 3)
      for (b in bytes) {
        val c = b.toInt() and 0xFF
        val keep =
            (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code ||
                c == '_'.code ||
                c == '.'.code ||
                c == '!'.code ||
                c == '~'.code ||
                c == '*'.code ||
                c == '\''.code ||
                c == '('.code ||
                c == ')'.code
        if (keep) {
          sb.append(c.toChar())
        } else {
          sb.append('%')
          sb.append(HEX[c shr 4])
          sb.append(HEX[c and 0xF])
        }
      }
      return sb.toString()
    }

    /** 百分号解码；非法转义返回 null（由调用方按非法链接处理）。 */
    private fun percentDecode(value: String): String? {
      if ('%' !in value) return value
      return try {
        // 替换 '+' 以免 URLDecoder 按表单规则把加号解成空格。
        URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
      } catch (_: IllegalArgumentException) {
        null
      } catch (_: java.io.UnsupportedEncodingException) {
        null
      }
    }

    /** 宽松解码：非法转义原样返回（对齐 Android `Uri.decode`）。 */
    private fun percentDecodeLenient(value: String): String = percentDecode(value) ?: value
  }
}

/**
 * 解析到绝对路径后的深链请求，用于跨 Activity 的一次性交接（[PendingDeepLinkOpen]）。
 */
@Parcelize
data class DeepLinkOpenRequest(
    val projectRoot: String,
    val fileRequest: PendingFileRequest?,
    /** [projectRoot] 是否已经记过“最近打开/上次项目”等簿记，避免交接时重复记录。 */
    val bookkeepingAlreadyRecorded: Boolean = false,
    /** 发起切换时打开的项目路径快照，避免全局指针已被覆盖导致同项目误判。 */
    val previousProjectPath: String? = null,
) : Parcelable

@Suppress("DEPRECATION")
fun Intent.getDeepLinkRequest(): DeepLinkRequest? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      getParcelableExtra(DeepLinkRequest.EXTRA_KEY, DeepLinkRequest::class.java)
    } else {
      getParcelableExtra(DeepLinkRequest.EXTRA_KEY) as? DeepLinkRequest
    }

@Suppress("DEPRECATION")
fun Intent.getPendingFileRequest(): PendingFileRequest? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      getParcelableExtra(PendingFileRequest.EXTRA_KEY, PendingFileRequest::class.java)
    } else {
      getParcelableExtra(PendingFileRequest.EXTRA_KEY) as? PendingFileRequest
    }

@Suppress("DEPRECATION")
inline fun <reified T : Parcelable> Bundle.getParcelableArrayListCompat(
    key: String,
): ArrayList<T>? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      getParcelableArrayList(key, T::class.java)
    } else {
      getParcelableArrayList(key)
    }
