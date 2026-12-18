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

import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * 判断一个相对路径是否安全地落在基准目录内。
 *
 * <p>面向攻击者可控制的输入（深链 URL 的文件路径段、zip 条目名等），只依赖纯 `java.io` /
 * `java.nio`，因此放在 `core/common` 供各模块共用。三层校验：
 *
 * 1. **词法拒绝**：空串、以 `/` 或 `\` 开头、按 `/` 与 `\` 切分后存在 `..` 段。按段而不是按
 *    子串判断——`notes..txt`、`a..b/c.kt` 是合法文件名，只有独立的 `..` 段才能指向父目录。
 * 2. **归一化包含**：`base.resolve(relativePath).normalize()` 必须严格落在 base 内
 *    （`startsWith` 且不等于 base），避免 `/project` 误判为 `/project-evil` 内。
 * 3. **真实路径包含**：对 base 与最近的已存在祖先做 `toRealPath()`（跟随符号链接）后再验证，
 *    防止项目目录内预先存在的符号链接逃逸。base 确认不存在时用最近祖先的 real path 判定；
 *    无法判定时返回 `Unverifiable`，绝不静默降级为仅词法判断。
 *
 * <p>不判断“目标本身是符号链接但指向 base 内”的情形——不同调用方策略不同（解压保留用户自己的
 * 符号链接，安装器拒绝穿过任何符号链接），由调用方在拿到 [Resolution.Contained] 后自行决定。
 */
class ContainedPathResolver(baseDir: File) {

  private val log = LoggerFactory.getLogger(ContainedPathResolver::class.java)

  internal val base: Path = baseDir.toPath().toAbsolutePath().normalize()

  /** [resolve] 的判定结果。三态：逃逸与“无法判定”都按失败处理，但调用方可分别提示。 */
  sealed interface Resolution {
    /** 已证明位于 base 内；[file] 是可用目标。 */
    data class Contained(val file: File) : Resolution

    /**
     * 拒绝：词法非法、逃逸、指向 base 自身，或文件系统校验无法担保。
     * [lexicalTarget] 仅在第 2 层通过、第 3 层拒绝时给出，便于调用方检查实际存在的东西（如符号链接）。
     */
    data class Rejected(val lexicalTarget: Path?) : Resolution

    /**
     * 无法判定包含关系：base、祖先存在性探测或最近祖先的真实路径解析遇到非“不存在”的失败
     * （如权限变更后的 EACCES、EIO）。不是逃逸，但因无法证明而拒绝。
     */
    data class Unverifiable(val cause: IOException) : Resolution
  }

  /**
   * 仅第 1、2 层：把 [relativePath] 解析到 base 内并归一化；词法拒绝、无法表示（如 NUL 字节
   * 导致的 `InvalidPathException`）或未严格落在 base 内时返回 null。
   */
  internal fun lexicalResolve(relativePath: String): Path? {
    if (isLexicallyRejected(relativePath)) {
      return null
    }
    val resolved =
        try {
          base.resolve(relativePath).normalize()
        } catch (_: InvalidPathException) {
          return null
        }
    if (resolved == base) {
      // "." 与 "./" 归一化到 base 自身——不是 base *内部* 的路径。
      return null
    }
    if (!resolved.startsWith(base)) {
      return null
    }
    return resolved
  }

  /**
   * 按三层规则判定 [relativePath] 是否在 base 内。
   *
   * <p>每次调用都会做同步磁盘 I/O（`toRealPath`、`readAttributes`），必须在后台线程调用。
   */
  fun resolve(relativePath: String): Resolution {
    val resolved = lexicalResolve(relativePath) ?: return Resolution.Rejected(null)

    // 每次调用都重新解析 base，而不是构造时缓存：调用方可能在 base 尚未创建时就构造 resolver，
    // 也可能在之后才于 base 内放入符号链接；且 notExists() 对“无法判定”也返回 false，
    // 不能当作“不存在”静默降级。只有确认 NoSuchFileException 才把判定移到最近已存在祖先。
    val realBase =
        try {
          base.toRealPath()
        } catch (_: java.nio.file.NoSuchFileException) {
          null
        } catch (e: IOException) {
          log.warn("Cannot resolve {} to a real path; refusing every path under it", base, e)
          return Resolution.Unverifiable(e)
        }

    var ancestor = resolved
    // 用 readAttributes(NOFOLLOW_LINKS) 探测，而不是 Files.exists()：exists() 对“不存在”和
    // “无法判定”都返回 false，会把无法检查的条目当作不存在并继续向上走，最终替一个未经验证的
    // 条目（可能是符号链接）担保。只有确认 NoSuchFileException 才继续上移。
    while (true) {
      try {
        Files.readAttributes(ancestor, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        break
      } catch (_: java.nio.file.NoSuchFileException) {
        ancestor = ancestor.parent ?: return Resolution.Rejected(resolved)
      } catch (e: IOException) {
        log.warn(
            "Cannot determine whether {} (an ancestor of {}) exists; refusing the path",
            ancestor,
            relativePath,
            e,
        )
        return Resolution.Unverifiable(e)
      }
    }

    // 每次调用重新 toRealPath，不缓存：缓存会在目录被替换成符号链接后给出过期答案。
    val realAncestor =
        try {
          ancestor.toRealPath()
        } catch (_: java.nio.file.NoSuchFileException) {
          // 悬空符号链接（含 base 本身是悬空链接）：没有真实路径可证明包含，直接拒绝。
          return Resolution.Rejected(resolved)
        } catch (e: IOException) {
          log.warn(
              "Cannot resolve {} (nearest existing ancestor of {}) to a real path; refusing the path",
              ancestor,
              relativePath,
              e,
          )
          return Resolution.Unverifiable(e)
        }
    if (realBase == null) {
      // base 确认不存在：上移停在 base 或其祖先，base 以下全是经第 1 层校验的普通段（无链接、无 ..），
      // 目标按构造位于 base 内，解析祖先即为完整判定。base 之上的符号链接是调用方 base 的所在位置，
      // 不是逃逸。
      return Resolution.Contained(resolved.toFile())
    }
    if (!realAncestor.startsWith(realBase)) {
      return Resolution.Rejected(resolved)
    }
    return Resolution.Contained(resolved.toFile())
  }

  companion object {
    /**
     * 仅第 1 层：在任何磁盘访问之前判断 [relativePath] 是否应被拒绝——空串、绝对路径
     * （前导 `/` 或 `\`）、或包含独立的 `..` 段。同时按 `/` 与 `\` 切分，避免把 Windows
     * 风格路径当作一个长文件名。
     *
     * <p>公开给写入方（如深链 URL 构建）复用同一规则，避免两处规则漂移。
     */
    fun isLexicallyRejected(relativePath: String): Boolean =
        relativePath.isEmpty() ||
            relativePath.startsWith("/") ||
            relativePath.startsWith("\\") ||
            relativePath.split('/', '\\').any { it == ".." }

    /**
     * [relativePath] 是否只是在命名 base 目录自身（`.`、`./` 等）。[resolve] 故意拒绝这类路径
     * （Contained 必须是 base 内部可用目标），但解压等调用方可以据此容忍根目录条目。
     * 词法拒绝优先：`/` 与 `\` 虽然也全是空段，但命名的是文件系统根而非 base。
     */
    fun namesBase(relativePath: String): Boolean =
        !isLexicallyRejected(relativePath) &&
            relativePath.split('/', '\\').all { it.isEmpty() || it == "." }
  }
}

/**
 * [ContainedPathResolver.resolve] 的单次调用便捷包装：包含则返回文件，否则返回 null。
 * 需要区分逃逸与文件系统失败时请直接使用 [ContainedPathResolver]。
 */
fun resolveWithinDirectory(baseDir: File, relativePath: String): File? {
  val resolution = ContainedPathResolver(baseDir).resolve(relativePath)
  return (resolution as? ContainedPathResolver.Resolution.Contained)?.file
}
