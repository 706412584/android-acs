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

package com.tom.rv2ide.proot

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters

/**
 * 把一个 rootfs 目录打包成 tar.gz，与 [RootfsExtractor] 互为逆操作。
 *
 * <p>遍历时不跟随符号链接：rootfs 里的 `/bin -> usr/bin` 等链接必须按链接本身写入，
 * 否则会把目标目录重复打进包里甚至陷入循环。文件权限、符号链接目标、硬链接（按首次
 * 出现的文件登记后写成 hardlink 条目）都会保留。
 *
 * <p>输出先写同目录临时文件，完成后再替换目标文件；中途失败不会留下半个归档。
 * 条目按名字排序，gzip 头时间戳固定为 0，便于重复打包得到稳定结果。
 */
object RootfsArchive {

  private const val REPORT_INTERVAL = 64L
  private const val BUFFER_SIZE = 64 * 1024
  private const val MODE_MASK = 0xFFF

  /**
   * 把 [rootfs] 目录打包到 [archive]。
   *
   * @param onProgress 每 64 个条目以及结束时回调，参数是已写入条目数与字节数
   * @throws IOException 源目录不存在或读写失败
   */
  @JvmStatic
  @Throws(IOException::class)
  fun pack(
      rootfs: File,
      archive: File,
      onProgress: ((files: Long, bytes: Long) -> Unit)? = null,
  ) {
    val rootPath = rootfs.toPath().toAbsolutePath().normalize()
    if (!Files.isDirectory(rootPath)) {
      throw IOException("rootfs 不是目录：${rootfs.absolutePath}")
    }
    val archivePath = archive.toPath().toAbsolutePath().normalize()
    val parentPath =
        archivePath.parent ?: throw IOException("归档路径无效：${archive.path}")
    Files.createDirectories(parentPath)
    val tempPath =
        parentPath.resolve(
            ".${archivePath.fileName}.tmp-${System.nanoTime()}-${System.identityHashCode(Thread.currentThread())}")
    val skipped =
        setOf(
            archivePath.toString(),
            tempPath.toString(),
        )

    var files = 0L
    var bytes = 0L
    val seenFiles = HashMap<Any, String>()

    fun report(entries: Long) {
      if (entries > 0L && entries % REPORT_INTERVAL == 0L) {
        onProgress?.invoke(entries, bytes)
      }
    }

    try {
      val gzipParams = GzipParameters().apply { setModificationTime(0L) }
      BufferedOutputStream(
              Files.newOutputStream(
                  tempPath,
                  StandardOpenOption.CREATE,
                  StandardOpenOption.TRUNCATE_EXISTING,
                  StandardOpenOption.WRITE,
              ),
              BUFFER_SIZE,
          )
          .use { output ->
            GzipCompressorOutputStream(output, gzipParams).use { gzip ->
              TarArchiveOutputStream(gzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                tar.setAddPaxHeadersForNonAsciiNames(true)

                fun addEntry(
                    entry: TarArchiveEntry,
                    path: Path,
                    regularBytes: Long = 0L,
                    writeContent: (() -> Unit)? = null,
                ) {
                  entry.mode = readMode(path)
                  runCatching { entry.setModTime(Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS)) }
                  if (regularBytes > 0L) {
                    entry.size = regularBytes
                  }
                  tar.putArchiveEntry(entry)
                  try {
                    writeContent?.invoke()
                  } finally {
                    tar.closeArchiveEntry()
                  }
                  files++
                  bytes += regularBytes
                  report(files)
                }

                fun walk(dir: Path) {
                  val children =
                      try {
                            Files.newDirectoryStream(dir).use { stream -> stream.toList() }
                          } catch (_: IOException) {
                            // proot 在 rootfs 里创建的挂载点目录（如 /apex、/system）权限常为
                            // 000；目录项本身已由调用方写入，读不到子项时跳过，避免整个快照失败。
                            return
                          } catch (_: SecurityException) {
                            return
                          }
                          .sortedBy { it.fileName.toString() }
                  for (rawChild in children) {
                    val child = rawChild.toAbsolutePath().normalize()
                    if (child.toString() in skipped) {
                      continue
                    }
                    val rel =
                        rootPath.relativize(child).toString().replace(File.separatorChar, '/')
                    if (rel.isEmpty() || rel == ".") {
                      continue
                    }
                    when {
                      Files.isSymbolicLink(child) -> {
                        val target = Files.readSymbolicLink(child).toString()
                        val entry = TarArchiveEntry(rel, TarConstants.LF_SYMLINK)
                        entry.linkName = target
                        entry.mode = readMode(child)
                        runCatching {
                          entry.setModTime(Files.getLastModifiedTime(child, LinkOption.NOFOLLOW_LINKS))
                        }
                        tar.putArchiveEntry(entry)
                        tar.closeArchiveEntry()
                        files++
                        report(files)
                      }
                      Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) -> {
                        addEntry(TarArchiveEntry("$rel/"), child)
                        walk(child)
                      }
                      Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS) -> {
                        val attrs =
                            runCatching {
                                  Files.readAttributes(
                                      child,
                                      BasicFileAttributes::class.java,
                                      LinkOption.NOFOLLOW_LINKS,
                                  )
                                }
                                .getOrNull()
                        val key = attrs?.fileKey()
                        val previous = if (key != null) seenFiles[key] else null
                        if (previous != null) {
                          val entry = TarArchiveEntry(rel, TarConstants.LF_LINK)
                          entry.linkName = previous
                          entry.mode = readMode(child)
                          runCatching {
                            entry.setModTime(
                                Files.getLastModifiedTime(child, LinkOption.NOFOLLOW_LINKS))
                          }
                          tar.putArchiveEntry(entry)
                          tar.closeArchiveEntry()
                          files++
                          report(files)
                        } else {
                          if (key != null) {
                            seenFiles[key] = rel
                          }
                          val size = Files.size(child)
                          val entry = TarArchiveEntry(rel)
                          addEntry(entry, child, size) {
                            Files.newInputStream(child).use { input ->
                              val buffer = ByteArray(BUFFER_SIZE)
                              while (true) {
                                val read = input.read(buffer)
                                if (read < 0) {
                                  break
                                }
                                tar.write(buffer, 0, read)
                              }
                            }
                          }
                        }
                      }
                      else -> {
                        // 设备节点、FIFO、socket 等特殊文件不进入归档。
                      }
                    }
                  }
                }

                walk(rootPath)
              }
            }
          }
      try {
        Files.move(
            tempPath,
            archivePath,
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
      } catch (e: AtomicMoveNotSupportedException) {
        Files.move(tempPath, archivePath, StandardCopyOption.REPLACE_EXISTING)
      }
    } catch (e: Exception) {
      runCatching { Files.deleteIfExists(tempPath) }
      if (e is IOException) {
        throw e
      }
      throw IOException("打包失败：${e.message ?: e.javaClass.simpleName}", e)
    }
    onProgress?.invoke(files, bytes)
  }

  private fun readMode(path: Path): Int {
    val options = arrayOf(LinkOption.NOFOLLOW_LINKS)
    val unixMode =
        runCatching { Files.getAttribute(path, "unix:mode", *options) as? Int }.getOrNull()
    if (unixMode != null) {
      return unixMode and MODE_MASK
    }
    val posixPermissions =
        runCatching { Files.getPosixFilePermissions(path, *options) }.getOrNull()
    if (posixPermissions != null) {
      return posixPermissionsToMode(posixPermissions)
    }
    // 文件系统不支持 POSIX 权限位时的兜底：按可读/可写/可执行给出常见默认值。
    val file = path.toFile()
    if (runCatching { Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)) {
      return 0b111_101_101 // 0755
    }
    return if (runCatching { file.canExecute() }.getOrDefault(false)) {
      0b111_101_101 // 0755
    } else {
      0b110_100_100 // 0644
    }
  }

  private fun posixPermissionsToMode(permissions: Set<PosixFilePermission>): Int {
    var mode = 0
    if (PosixFilePermission.OWNER_READ in permissions) mode = mode or 0b100_000_000
    if (PosixFilePermission.OWNER_WRITE in permissions) mode = mode or 0b010_000_000
    if (PosixFilePermission.OWNER_EXECUTE in permissions) mode = mode or 0b001_000_000
    if (PosixFilePermission.GROUP_READ in permissions) mode = mode or 0b000_100_000
    if (PosixFilePermission.GROUP_WRITE in permissions) mode = mode or 0b000_010_000
    if (PosixFilePermission.GROUP_EXECUTE in permissions) mode = mode or 0b000_001_000
    if (PosixFilePermission.OTHERS_READ in permissions) mode = mode or 0b000_000_100
    if (PosixFilePermission.OTHERS_WRITE in permissions) mode = mode or 0b000_000_010
    if (PosixFilePermission.OTHERS_EXECUTE in permissions) mode = mode or 0b000_000_001
    return mode
  }
}
