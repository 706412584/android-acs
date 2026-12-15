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
import java.util.TimeZone
import kotlin.math.abs

/** 一条目录绑定：宿主路径 [host] 在容器内表现为 [guest]。 */
data class Binding(val host: String, val guest: String) {
  companion object {
    /** 宿主与容器内使用同一个路径，模型看到的路径不需要换算。 */
    fun same(path: String): Binding = Binding(path, path)
  }
}

/**
 * proot 与 rootfs 的位置，以及 proot 启动参数的拼装。
 *
 * <p>只依赖 `java.io`，不依赖 Android，因此可以在 JVM 上直接单测——启动参数里每一个
 * 选项的位置都是真机上踩出来的，改动前必须有用例守住。
 *
 * <p>proot 全套放在 [prootDir]（即 `nativeLibraryDir`）：那是 App 私有目录里唯一允许
 * execve 的位置。文件名带 `lib` 前缀、`.so` 后缀只是为了通过安装器的规则，它们实际是
 * 可执行程序。
 */
class ProotLayout
@JvmOverloads
constructor(
    val prootDir: File,
    val linuxDir: File,
    /**
     * 当前进程是否为 64 位。
     *
     * <p>决定 rootfs 用 arm64 还是 armhf。看的是进程而不是设备：64 位设备上装了
     * v7a 的包时，进程是 32 位的，`nativeLibraryDir` 里也只有 v7a 的 proot。
     */
    private val is64Bit: Boolean,
    /** rootfs 目录名，默认是固定版本的 Ubuntu base。多个 rootfs 并存时用它区分。 */
    val rootfsName: String = DEFAULT_ROOTFS_NAME,
    /** 是否给 proot 设置 `PROOT_NO_SECCOMP=1`（部分设备上 seccomp 加速与 proot 不兼容）。 */
    val noSeccomp: Boolean = false,
) {

  companion object {
    const val UBUNTU_SERIES = UbuntuBase.SERIES
    const val UBUNTU_VERSION = UbuntuBase.VERSION

    /** 默认 rootfs 目录名。 */
    const val DEFAULT_ROOTFS_NAME = "ubuntu-$UBUNTU_SERIES"

    /** rootfs 根目录下的完成标记，内容为 rootfs 版本。有它才算是「已安装」。 */
    const val MARKER = ".acs-ubuntu-version"

    /** 解压时的临时目录名。解压完成并初始化后原子改名为 [rootfs]。 */
    const val STAGING_NAME = "ubuntu-staging"

    private val PROOT_FILES =
        listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")
  }

  /** rootfs 存放位置。必须放在 App 私有目录：rootfs 含大量符号链接与硬链接，外部存储不支持。 */
  val rootfs: File = File(linuxDir, rootfsName)

  /** 当前 rootfs 的解压临时目录，每个 rootfs 各用一份，避免并发安装时互相覆盖。 */
  val stagingDir: File
    get() = File(linuxDir, "$rootfsName-staging")

  /** 当前 rootfs 的归档文件名。 */
  val archiveName: String
    get() = "$rootfsName.tar.gz"

  /** 当前 rootfs 的归档文件位置。 */
  val archiveFile: File
    get() = File(linuxDir, archiveName)

  private val prootBin = File(prootDir, "libproot.so")
  private val prootLoader = File(prootDir, "libproot-loader.so")
  private val prootLoader32 = File(prootDir, "libproot-loader32.so")

  /** Ubuntu 对当前进程架构的叫法：arm64 或 armhf。 */
  val ubuntuAbi: String = if (is64Bit) "arm64" else "armhf"

  /** proot 本体与 loader 是否就位。32 位架构没有 loader32，所以不要求它。 */
  val isProotAvailable: Boolean
    get() = prootBin.isFile && prootLoader.isFile

  /**
   * rootfs 是否已安装。
   *
   * <p>判据是 `usr/bin` 加完成标记，而不是 `bin`：Ubuntu 的 `/bin` 是指向 `usr/bin` 的
   * 符号链接，`File.isDirectory` 对软链返回 false，用它会得出「装好了却说没装」的结论。
   * 完成标记在初始化写完后才出现，所以「解压到一半」的目录不会被当成已安装。
   */
  val isRootfsInstalled: Boolean
    get() = File(rootfs, "usr/bin").isDirectory && File(rootfs, MARKER).isFile

  /** 缺失的 proot 文件（诊断用）。 */
  fun missingProotFiles(): List<String> = PROOT_FILES.filter { !File(prootDir, it).isFile }

  /**
   * 构造 proot 的命令行。
   *
   * <p>每一条都有理由，删掉任何一条都会让某类程序起不来：
   * <ul>
   *   <li>`/dev`、`/proc`、`/sys`：缺了连 shell 都跑不起来
   *   <li>`/system`、`/apex`：宿主的动态库与动态链接器。`/system/bin/linker64` 是指向
   *       `/apex/com.android.runtime/bin/linker64` 的软链，不绑 `/apex` 时 bionic 程序
   *       报「not found」——那是找不到解释器，不是缺库
   *   <li>`-0`：伪 root。apt 和 dpkg 需要 uid 0 才肯工作
   *   <li>`--link2symlink`：App 私有目录禁止建硬链接，dpkg 解包时需要它把硬链接降级为
   *       符号链接。**必须紧挨客户机命令**，proot 对选项的位置敏感
   * </ul>
   *
   * @param bindings 额外的目录绑定，排在系统绑定之后
   * @param fakeProcBinds `/proc` 替身文件的绑定（形如 `宿主路径:/proc/stat`）。必须排在
   *   `-b /proc` 之后才能覆盖父级绑定
   * @param workDir 容器内的初始工作目录（proot 的 `-w`）。目录必须在容器内存在
   * @param guestCommand 要执行的客户机命令。proot 不做 shell 解析，整串命令要作为一个元素传入
   * @param hasApex `/apex` 是否存在。Android 9 及以下没有它，绑定不存在的路径会让 proot 直接报错
   */
  fun buildArgv(
      bindings: List<Binding> = emptyList(),
      fakeProcBinds: List<String> = emptyList(),
      workDir: String? = null,
      guestCommand: List<String>,
      hasApex: Boolean = File("/apex").isDirectory,
  ): List<String> {
    val argv = mutableListOf<String>()
    argv += listOf(prootBin.absolutePath, "-r", rootfs.absolutePath, "-b", "/dev", "-b", "/proc")
    for (bind in fakeProcBinds) {
      argv += listOf("-b", bind)
    }
    argv += listOf("-b", "/sys", "-b", "/system", "-0")
    if (hasApex) {
      argv += listOf("-b", "/apex")
    }
    // 把 proot 自己的启动日志压到最低，否则一屏内部信息会糊在提示符之前。
    argv += listOf("-v", "-1")
    for (binding in bindings) {
      argv += listOf("-b", "${binding.host}:${binding.guest}")
    }
    if (workDir != null) {
      argv += listOf("-w", workDir)
    }
    argv += "--link2symlink"
    argv += guestCommand
    return argv
  }

  /**
   * 容器内的环境变量。
   *
   * <p>proot 不继承宿主环境，所以这里必须给全，缺一个 proot 就起不来。调用方要先放一份
   * 宿主环境再叠加这一份，见 [containerEnvironment]。
   */
  fun buildEnv(nowMs: Long = System.currentTimeMillis()): Map<String, String> {
    val env = LinkedHashMap<String, String>()
    // proot 自己的临时目录。放 rootfs 的 tmp 而不是 App cache：系统清理 cache
    // 会让正在运行的 proot 突然失去临时空间。
    env["PROOT_TMP_DIR"] = File(rootfs, "tmp").apply { mkdirs() }.absolutePath
    // Termux 版 proot 的 loader 是分离的，必须显式指路，否则无法注入子进程。
    env["PROOT_LOADER"] = prootLoader.absolutePath
    // 32 位架构没有 loader32（它只用于运行 32 位的客户机程序）。
    if (prootLoader32.isFile) {
      env["PROOT_LOADER_32"] = prootLoader32.absolutePath
    }
    // proot 动态链接 libtalloc 与 libandroid-shmem，它们与 proot 同在 nativeLibraryDir。
    // 最前面放兼容库目录：32 位 proot 的 DT_NEEDED 是 libtalloc.so.2，这个软链
    // 只能运行时建（见 ContainerHeal.ensureCompatLibs）。
    //
    // 系统库目录按进程位数分开写：32 位进程的链接器命名空间不允许加载 lib64 下的库，
    // 把 /system/lib64 放进 LD_LIBRARY_PATH 会让它选到 64 位的 libc.so 然后启动失败
    // （真机实测：CANNOT LINK EXECUTABLE "libproot.so": library "libc.so" ... not accessible）。
    val compatDir = File(linuxDir, ContainerHeal.COMPAT_LIB_DIR)
    val systemLibs = if (is64Bit) "/system/lib64:/system/lib" else "/system/lib"
    env["LD_LIBRARY_PATH"] = "${compatDir.absolutePath}:${prootDir.absolutePath}:$systemLibs"
    // libandroid-shmem 把 SysV IPC 的 key 映射到编译期写死的 Termux 路径
    // （/data/data/com.termux/...），本 App 写不进去，proot 会无限重试直到卡死。
    // 置空后 proot 改用自带的 memfd 实现。
    env["PROOT_DONT_SHARE_LIBANDROID_SHMEM"] = "1"
    if (noSeccomp) {
      // 部分内核/设备上 proot 的 seccomp 加速会出问题，退回 ptrace 模式。
      env["PROOT_NO_SECCOMP"] = "1"
    }
    env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    env["HOME"] = "/root"
    env["TERM"] = "xterm-256color"
    env["LANG"] = "C.UTF-8"
    // 宿主的 TMPDIR 指向容器内不存在的路径，必须覆盖。
    env["TMPDIR"] = "/tmp"
    // 容器内时区跟随手机。镜像默认 UTC，不设的话日志与文件时间会差几个小时。
    env["TZ"] = timeZoneName(nowMs = nowMs)
    // CA 根证书的路径兜底：部分静态链接的工具不读 Debian 系的默认路径。
    env["SSL_CERT_FILE"] = "/etc/ssl/certs/ca-certificates.crt"
    env["SSL_CERT_DIR"] = "/etc/ssl/certs"
    // git 在外部存储上会因「属主与当前用户不一致」拒绝操作（dubious ownership）。
    // 单用户沙盒，全量放行。
    env["GIT_CONFIG_COUNT"] = "1"
    env["GIT_CONFIG_KEY_0"] = "safe.directory"
    env["GIT_CONFIG_VALUE_0"] = "*"
    return env
  }

  /**
   * 启动 proot 进程所用的完整环境：宿主环境去掉会干扰容器的变量，再叠加容器变量。
   *
   * <p>必须从宿主环境起步：proot 本身是 Android 上的动态链接程序，缺了 `ANDROID_ROOT`
   * 等系统变量会启动失败。`ProcessBuilder` 默认就是继承宿主环境，但终端的会话接口要求
   * 传入完整的环境数组，所以这里提供合并后的结果。
   *
   * @param source 宿主环境，默认取当前进程的
   */
  fun containerEnvironment(
      source: Map<String, String> = System.getenv(),
      nowMs: Long = System.currentTimeMillis(),
  ): Map<String, String> {
    val env = LinkedHashMap<String, String>()
    for ((key, value) in source) {
      if (key != "LD_PRELOAD" && key != "TMP" && key != "TEMP") {
        env[key] = value
      }
    }
    // LD_PRELOAD：宿主的 termux-exec 会改写 execve 的路径，必须去掉。
    // TMP 与 TEMP：宿主临时目录在容器内不存在，程序按它拼路径会因为目录不存在而失败。
    env.putAll(buildEnv(nowMs))
    return env
  }

  /**
   * 容器内的时区名。
   *
   * <p>rootfs 里有对应的 zoneinfo 文件时用 IANA 名（`Asia/Shanghai`）；精简的 base 镜像
   * 不带 tzdata，此时退回按 UTC 偏移的 POSIX 写法。
   */
  fun timeZoneName(
      zoneId: String = TimeZone.getDefault().id,
      offsetMs: Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()),
      nowMs: Long = System.currentTimeMillis(),
  ): String {
    if (File(rootfs, "usr/share/zoneinfo/$zoneId").isFile) {
      return zoneId
    }
    val minutes = offsetMs / 60_000
    val sign = if (minutes >= 0) "+" else "-"
    val absMinutes = abs(minutes)
    val hours = absMinutes / 60
    val rest = absMinutes % 60
    // POSIX 时区的符号与直觉相反（东八区写作 -8），名字按直观方向显示。
    val offsetSign = if (sign == "+") "-" else "+"
    return "<UTC$sign$hours>$offsetSign$hours" + if (rest != 0) ":$rest" else ""
  }
}
