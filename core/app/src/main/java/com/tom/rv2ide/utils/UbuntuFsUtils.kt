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

package com.tom.rv2ide.utils

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Ubuntu 文件系统操作的小工具：不跟随符号链接的遍历/删除、以及硬链接去重的目录大小。
 *
 * <p>rootfs 里大量使用符号链接（`bin -> usr/bin`、`/etc/alternatives/...`）。
 * `File.deleteRecursively()` 会跟随符号链接目录，可能删到 rootfs 之外的内容，
 * 因此所有删除与统计都必须使用这里的 no-follow 实现。
 */
internal object UbuntuFs {

  /** 串行化 rootfs 级操作（快照、导入、清理等）。 */
  val lock = Any()

  /** 递归统计 [root] 中普通文件的字节数；不跟随符号链接，硬链接只计一次。 */
  fun directoryBytes(root: File): Long {
    return try {
      val path = root.toPath()
      if (Files.isSymbolicLink(path)) return 0L
      if (!Files.exists(path)) return 0L
      if (Files.isRegularFile(path)) return Files.size(path)
      var total = 0L
      val seen = HashSet<Any>()
      Files.walkFileTree(
          path,
          object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
              if (attrs.isRegularFile) {
                val key = attrs.fileKey()
                if (key == null || seen.add(key)) {
                  total += attrs.size()
                }
              }
              return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                FileVisitResult.CONTINUE
          },
      )
      total
    } catch (_: IOException) {
      0L
    } catch (_: SecurityException) {
      0L
    }
  }

  /**
   * 删除文件或目录树。不跟随符号链接：符号链接本身被删除，指向的目标不受影响。
   * @return 删除后目标是否已不存在
   */
  fun deleteTreeNoFollow(file: File): Boolean {
    val path = file.toPath()
    return try {
      if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        return true
      }
      if (Files.isSymbolicLink(path) || !Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        Files.deleteIfExists(path)
        return !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
      }
      Files.walkFileTree(
          path,
          object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
              runCatching { Files.deleteIfExists(file) }
              return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
              // 悬空符号链接等无法读取属性的条目，直接删链接本身。
              runCatching { Files.deleteIfExists(file) }
              return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
              runCatching { Files.deleteIfExists(dir) }
              return FileVisitResult.CONTINUE
            }
          },
      )
      !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) {
      false
    } catch (_: SecurityException) {
      false
    }
  }

  /** 清空 [dir] 的直接子项（不跟随符号链接），返回删除前统计到的字节数（近似释放量）。 */
  fun wipeDirContents(dir: File): Long {
    if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return 0L
    val children = dir.listFiles() ?: return 0L
    val before = directoryBytes(dir)
    for (child in children) {
      deleteTreeNoFollow(child)
    }
    return before
  }

  /** 距离 [dir] 所在文件系统最近的可用空间；目录不存在时向上找已存在的父目录。 */
  fun freeSpace(dir: File): Long {
    var current: File? = dir
    while (current != null && !current.exists()) {
      current = current.parentFile
    }
    return runCatching { current?.usableSpace ?: 0L }.getOrDefault(0L)
  }
}
