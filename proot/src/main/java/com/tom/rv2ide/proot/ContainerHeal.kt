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

import java.io.File
import java.io.InputStream
import java.nio.file.Files

/**
 * 每次进入容器前要做的修复。全部是幂等的文件操作，不联网，也不需要启动容器。
 *
 * <p><b>为什么每次都做而不是只在安装时做一次</b>：有几项依赖 App 当前所在的环境，
 * 环境变了之后旧 rootfs 不会自己跟上。它们都很便宜（几次读写），放在容器入口上，
 * 终端、AI 命令、安装脚本都会经过这里。
 */
object ContainerHeal {

  /** 打包在本模块 assets 里的 CA 根证书（Mozilla 的证书清单）。 */
  const val CA_BUNDLE_ASSET = "ca-certificates.crt"

  private const val CA_BUNDLE_PATH = "etc/ssl/certs/ca-certificates.crt"

  /** DNS。Ubuntu base 的 `/etc/resolv.conf` 是指向 systemd-resolved 的软链，proot 下不可用。 */
  private const val RESOLV_CONF = "nameserver 223.5.5.5\nnameserver 119.29.29.29\n"

  /** 兼容库软链所在目录（位于 rootfs 之外的可写位置）。 */
  const val COMPAT_LIB_DIR = "libcompat"

  /**
   * 为 32 位 proot 补库名软链。
   *
   * <p>Termux 的 32 位 proot 的 DT_NEEDED 是 `libtalloc.so.2`，而 64 位是 `libtalloc.so`。
   * jniLibs 里的文件只能叫 `lib*.so`（安装器只解压这个形态），所以 `libtalloc.so.2`
   * 只能运行时建：在可写目录建一个指向 `nativeLibraryDir/libtalloc.so` 的软链，
   * 由 [ProotLayout.buildEnv] 放进 `LD_LIBRARY_PATH` 的最前面。64 位下没有这个名字的
   * 需求，这个软链存在也无害。
   *
   * @return 兼容库目录，一直存在
   */
  fun ensureCompatLibs(linuxDir: File, nativeLibDir: File): File {
    val dir = File(linuxDir, COMPAT_LIB_DIR).apply { mkdirs() }
    val target = File(nativeLibDir, "libtalloc.so")
    if (!target.isFile) {
      return dir
    }
    val link = File(dir, "libtalloc.so.2")
    val current =
        runCatching { Files.readSymbolicLink(link.toPath()).toString() }.getOrNull()
    if (current == target.absolutePath) {
      return dir
    }
    runCatching {
      // App 每次更新后 nativeLibraryDir 都会变，旧链接必须重建。
      Files.deleteIfExists(link.toPath())
      Files.createSymbolicLink(link.toPath(), target.toPath())
    }
    return dir
  }

  /**
   * 确保 rootfs 里有 CA 根证书。
   *
   * <p>没有它的时候，curl、wget、git 和 apt 的 https 请求都会报「certificate verify
   * failed」；而装 `ca-certificates` 这个包本身又要联网，形成死循环。所以先放一份进去，
   * 之后包管理器装上同名文件时会自行覆盖，不冲突。
   *
   * @param openBundle 打开证书清单的输入流，由调用方关闭
   */
  fun ensureCaBundle(rootfs: File, openBundle: () -> InputStream) {
    runCatching {
      val bundle = File(rootfs, CA_BUNDLE_PATH)
      // 已经有内容就不动：可能是用户自己装的版本。
      if (bundle.isFile && bundle.length() > 0L) {
        return@runCatching
      }
      bundle.parentFile?.mkdirs()
      openBundle().use { input -> bundle.outputStream().use { input.copyTo(it) } }
    }
  }

  /** `/etc/resolv.conf` 丢失或没有域名服务器时补回。用户或网络工具写过有效内容时不覆盖。 */
  fun ensureResolvConf(rootfs: File) {
    runCatching {
      val conf = File(rootfs, "etc/resolv.conf")
      if (conf.isFile && runCatching { conf.readText().contains("nameserver") }.getOrDefault(false)) {
        return@runCatching
      }
      conf.delete()
      conf.parentFile?.mkdirs()
      conf.writeText(RESOLV_CONF)
    }
  }

  /** 从 `/proc/self/status` 的内容里取出进程所在的附加组。 */
  fun hostGroupIds(processStatus: String): List<Int> =
      processStatus
          .lineSequence()
          .firstOrNull { it.startsWith("Groups:") }
          ?.substringAfter(':')
          ?.trim()
          ?.split(' ')
          ?.mapNotNull { it.toIntOrNull() }
          .orEmpty()

  /**
   * 把宿主进程的附加组补进容器的 `/etc/group`。
   *
   * <p>App 进程带着 Android 宿主分配的附加组（网络、everybody、按应用分配的数据组等），
   * 这些组号在 rootfs 的 `/etc/group` 里没有条目，容器里的 `id` 和 `groups` 会报
   * 「cannot find name for group ID」——Ubuntu 的 bashrc 每开一个 shell 都会调用一次。
   * App 更新后组号会变，所以每次进容器前按当前进程同步。组名只是占位，没有权限含义。
   */
  fun ensureHostGroups(rootfs: File, groupIds: List<Int>) {
    runCatching {
      if (groupIds.isEmpty()) {
        return@runCatching
      }
      val groupFile = File(rootfs, "etc/group")
      if (!groupFile.isFile) {
        return@runCatching
      }
      val existing = groupFile.readText()
      val missing = groupIds.filter { !existing.contains(":x:$it:") }
      if (missing.isEmpty()) {
        return@runCatching
      }
      val text = StringBuilder()
      if (existing.isNotEmpty() && !existing.endsWith("\n")) {
        text.append('\n')
      }
      for (gid in missing) {
        text.append("gid_").append(gid).append(":x:").append(gid).append(":\n")
      }
      groupFile.appendText(text.toString())
    }
  }

  /**
   * 修复 dpkg 环境里已知的破损形态。
   *
   * <p>proot 的 `--link2symlink` 会把 dpkg 建的临时硬链接转成符号链接，而链接目标是
   * 宿主的绝对路径（`/data/data/...`），在容器内不存在。于是链条上的程序悬空：
   * `perl` 悬空会让一堆包的配置脚本以 127 退出，`/var/lib/dpkg` 里的状态文件悬空会让
   * dpkg 的状态轮换失败、丢掉已安装包的登记。
   *
   * <p>从宿主看这些链接是通的，必须按容器视角逐级解析。修复办法是重建指向真实文件的
   * 相对链接，或者删掉已经没有目标的悬空链接。
   */
  fun ensureDpkgIntegrity(rootfs: File) {
    runCatching {
      val binDir = File(rootfs, "usr/bin")
      if (binDir.isDirectory) {
        val perl = File(binDir, "perl")
        if (!containerExists(rootfs, perl)) {
          // 真实文件必须是非链接的普通文件。
          val real =
              binDir.listFiles()
                  ?.firstOrNull {
                    it.name.matches(Regex("perl5\\.\\d+-(aarch64|arm|x86_64)(-linux-[a-z]+)?")) &&
                        it.isFile &&
                        !Files.isSymbolicLink(it.toPath())
                  }
                  ?.name
          // 真实文件也不在（perl 被卸载了）就不动，留给包管理器自己处理。
          if (real != null) {
            perl.delete()
            Files.createSymbolicLink(perl.toPath(), File(real).toPath())
          }
        }
      }
      val dpkgDir = File(rootfs, "var/lib/dpkg")
      val dpkgFiles = dpkgDir.listFiles() ?: return@runCatching
      for (file in dpkgFiles) {
        if (Files.isSymbolicLink(file.toPath()) && !containerExists(rootfs, file)) {
          file.delete()
        }
      }
    }
  }

  /**
   * 文件在容器视角是否可达：符号链接逐级解析（绝对目标拼到 rootfs 内判断），
   * 链条断在任何一级都算不可达。
   */
  fun containerExists(rootfs: File, file: File, depth: Int = 0): Boolean {
    if (depth > 4) {
      return true
    }
    if (!Files.isSymbolicLink(file.toPath())) {
      return file.exists()
    }
    val target = runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull() ?: return file.exists()
    val next =
        if (target.startsWith("/")) File(rootfs, target.trimStart('/')) else File(file.parentFile, target)
    return containerExists(rootfs, next, depth + 1)
  }
}
