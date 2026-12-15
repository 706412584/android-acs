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

import android.system.ErrnoException
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream

/** 解压 rootfs 时用到的几个文件操作。抽成接口是为了能在 JVM 上用记录型实现做单测。 */
interface FileOps {
  /** 创建一个符号链接：[link] 指向 [target]。 */
  @Throws(IOException::class) fun symlink(target: String, link: File)

  /** 创建一个硬链接：[link] 与 [existing] 是同一个文件。 */
  @Throws(IOException::class) fun hardlink(existing: File, link: File)

  /** 设置权限位（低 9 位，`rwxrwxrwx`）。 */
  @Throws(IOException::class) fun chmod(path: File, mode: Int)
}

/** 设备上使用的实现，基于 `android.system.Os`。 */
class AndroidFileOps : FileOps {

  override fun symlink(target: String, link: File) = wrap { android.system.Os.symlink(target, link.absolutePath) }

  override fun hardlink(existing: File, link: File) =
      wrap { android.system.Os.link(existing.absolutePath, link.absolutePath) }

  override fun chmod(path: File, mode: Int) = wrap { android.system.Os.chmod(path.absolutePath, mode) }

  private inline fun wrap(action: () -> Unit) {
    try {
      action()
    } catch (e: ErrnoException) {
      throw IOException("文件操作失败：${e.message}（errno ${e.errno}）", e)
    }
  }
}

/**
 * 把 rootfs 的 tar.gz 解压到一个目录。
 *
 * <p>不用系统的 tar 命令：toybox 的 tar 在旧版本上选项不全，而且要另外启动进程。
 * 用 commons-compress 在进程内解压，可以逐项处理三种容易出错的条目：
 *
 * <ul>
 *   <li><b>符号链接必须原样重建</b>。Ubuntu 的目录结构大量依赖软链（`bin -> usr/bin`、
 *       `/etc/alternatives/...`）。当成普通文件写会得到一个空文件，于是 `/bin` 不是目录，
 *       容器起来后所有命令都找不到。
 *   <li><b>硬链接</b>。App 私有目录禁止建硬链接（link(2) 被 SELinux 拦截），失败时退化为
 *       相对符号链接，避免多调用二进制被复制成多份（Ubuntu 26.04 base 的 coreutils 有
 *       114 个 applet 指向同一个 10.5MB 文件，逐个复制会让 rootfs 膨胀约 1.2GB）；
 *       文件系统连符号链接也不支持时才复制内容。当成普通文件写同样会得到空文件。
 *   <li><b>权限位必须完整设置</b>。只用 `File.setExecutable` 只能改所有者那一位，其余位
 *       取决于 umask，结果得到 `7xx` 而不是 `755`，其他用户读不了、执行不了。
 * </ul>
 *
 * <p>目录的权限放在全部文件写完之后统一设置，并且从最深的目录开始：中途把目录设成
 * 只读会阻断后续往里面写文件。
 */
object RootfsExtractor {

  private const val OWNER_EXEC = 0b001_000_000
  private const val OWNER_WRITE = 0b010_000_000
  private const val PERMISSION_BITS = 0b111_111_111
  private const val OWNER_RWX = 0b111_000_000

  /**
   * 解压 [archive] 到 [dest]。
   *
   * @param onProgress 每解出 64 个条目调用一次，参数是已解出的条目数与字节数。
   *   rootfs 有一万多个条目，解压要几分钟，界面靠它显示进展
   * @throws IOException 压缩包损坏或写入失败
   */
  fun extract(
      archive: File,
      dest: File,
      ops: FileOps,
      onProgress: ((entries: Long, bytes: Long) -> Unit)? = null,
  ) {
    val pendingDirModes = ArrayList<Pair<File, Int>>()
    // 创建失败的符号链接：等全部解完后再把目标内容复制过来。
    val pendingLinks = ArrayList<Pair<File, String>>()
    var entries = 0L
    var bytes = 0L

    val input = BufferedInputStream(archive.inputStream(), 64 * 1024)
    TarArchiveInputStream(GzipCompressorInputStream(input, true)).use { tar ->
      while (true) {
        val entry = tar.nextTarEntry ?: break
        entries++
        bytes += entry.size.coerceAtLeast(0L)
        if (entries % 64 == 0L) {
          onProgress?.invoke(entries, bytes)
        }
        val target = safeResolve(dest, entry.name) ?: continue
        when {
          entry.isDirectory -> {
            target.mkdirs()
            // 目录至少要让所有者可读写和进入：镜像里有些目录的权限是 0600 之类的，
            // 在 Docker 里靠 root 的特权穿越，这里不行。
            pendingDirModes.add(target to (entry.mode or OWNER_RWX))
          }
          entry.isSymbolicLink -> {
            target.parentFile?.mkdirs()
            deleteQuietly(target)
            try {
              // 目标可能是相对路径也可能是绝对路径，原样创建，由 proot 在容器内解析。
              ops.symlink(entry.linkName, target)
            } catch (e: IOException) {
              pendingLinks.add(target to entry.linkName)
            }
          }
          entry.isLink -> {
            val source = safeResolve(dest, entry.linkName)
            target.parentFile?.mkdirs()
            deleteQuietly(target)
            if (source != null) {
              val hardlinkCreated =
                  try {
                    ops.hardlink(source, target)
                    true
                  } catch (e: IOException) {
                    false
                  }
              if (!hardlinkCreated) {
                // Android 的 App 私有目录禁止 link(2)。硬链接主要来自多调用二进制：
                // 逐个复制会让 Ubuntu 26.04 base 的 coreutils 从 10.5MB 膨胀到 1.2GB。
                // 用相对符号链接保留单份存储；目标在归档后部尚未解出时也能先建链接。
                val parent = target.parentFile
                val relative =
                    if (parent != null) {
                      parent
                          .toPath()
                          .relativize(source.toPath())
                          .toString()
                          .replace(File.separatorChar, '/')
                    } else {
                      source.absolutePath
                    }
                try {
                  ops.symlink(relative, target)
                } catch (e: IOException) {
                  // 文件系统连符号链接也不支持时，最后退回复制内容。
                  if (source.isFile) {
                    source.copyTo(target, overwrite = true)
                    applyMode(target, entry.mode, ops)
                  }
                }
              }
            }
          }
          else -> {
            target.parentFile?.mkdirs()
            deleteQuietly(target)
            target.outputStream().buffered().use { tar.copyTo(it) }
            applyMode(target, entry.mode, ops)
          }
        }
      }
    }

    // 全部文件写完后统一设置目录权限，从最深的目录开始，避免父目录先变成只读。
    pendingDirModes
        .sortedByDescending { it.first.path.length }
        .forEach { (dir, mode) -> applyMode(dir, mode, ops) }
    copyUnlinkedTargets(pendingLinks, dest)
    onProgress?.invoke(entries, bytes)
  }

  /** 按 tar 条目里的权限位设置文件的权限。 */
  private fun applyMode(file: File, mode: Int, ops: FileOps) {
    try {
      ops.chmod(file, mode and PERMISSION_BITS)
    } catch (e: IOException) {
      // chmod 不可用时的降级办法，不完整，但比完全不设要好。
      if (mode and OWNER_EXEC != 0) {
        file.setExecutable(true, false)
      }
      file.setReadable(true, false)
      if (mode and OWNER_WRITE != 0) {
        file.setWritable(true, false)
      }
    }
  }

  /**
   * 创建失败的符号链接，在目标文件解出来之后用它的内容顶替。
   *
   * <p>只有在文件系统不支持符号链接时才会走到这里。多占一份空间，但保证
   * `/bin/sh` 这类关键链接不会缺失。目标始终不存在则放弃，留给运行期依赖去提供。
   */
  private fun copyUnlinkedTargets(pending: List<Pair<File, String>>, dest: File) {
    for ((link, linkName) in pending) {
      runCatching {
        // 链接目标是绝对路径时相对 rootfs 根目录解析，否则相对链接所在的目录。
        val targetPath =
            if (linkName.startsWith("/")) {
              linkName
            } else {
              val parent = link.parentFile?.toRelativeString(dest)?.takeIf { it != "." }
              (if (parent != null) "$parent/" else "") + linkName
            }
        val source = safeResolve(dest, targetPath) ?: return@runCatching
        if (source.isFile && source.length() > 0L) {
          deleteQuietly(link)
          link.parentFile?.mkdirs()
          source.copyTo(link, overwrite = true)
        }
      }
    }
  }

  /**
   * 把归档里的条目名换算成 [base] 下的路径，并确认它没有越出 [base]。
   *
   * <p>归档条目里可以写 `../../etc/passwd` 这样的相对路径，直接拼接会写到目标目录之外。
   * 镜像来自官方源，这一步是便宜的防御。
   *
   * @return 越界的条目返回 null
   */
  fun safeResolve(base: File, name: String): File? {
    val cleaned = name.trimStart('/')
    if (cleaned.isEmpty() || cleaned == ".") {
      return null
    }
    val target = File(base, cleaned)
    val basePath = base.canonicalFile.toPath()
    return if (target.canonicalFile.toPath().startsWith(basePath)) target else null
  }

  /** 删除可能已存在的同名条目。目标是符号链接时删的是链接本身，不会碰到它指向的文件。 */
  private fun deleteQuietly(file: File) {
    file.delete()
  }
}
