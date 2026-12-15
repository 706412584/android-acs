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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 守住 proot 启动参数和环境变量的写法：这些位置和取值都是真机上踩出来的，
 * 改错一处，容器就起不来或者 apt 出错。
 */
class ProotLayoutTest {

  @get:Rule val tmp = TemporaryFolder()

  private lateinit var prootDir: File
  private lateinit var linuxDir: File

  @Before
  fun setUp() {
    prootDir = tmp.newFolder("native")
    linuxDir = tmp.newFolder("linux")
  }

  private fun layout(
      is64Bit: Boolean = true,
      rootfsName: String = ProotLayout.DEFAULT_ROOTFS_NAME,
      noSeccomp: Boolean = false,
  ) = ProotLayout(prootDir, linuxDir, is64Bit, rootfsName, noSeccomp)

  private fun touch(dir: File, name: String) = File(dir, name).apply { writeText("") }

  // ---------- 启动参数 ----------

  @Test
  fun argvStartsWithProotAndRootfs() {
    val l = layout()
    val argv = l.buildArgv(guestCommand = listOf("/bin/true"), hasApex = false)
    assertEquals(File(prootDir, "libproot.so").absolutePath, argv[0])
    assertEquals(listOf("-r", l.rootfs.absolutePath), argv.subList(1, 3))
  }

  @Test
  fun fakeProcBindsFollowProcBindDirectly() {
    // 替身文件的绑定必须排在 -b /proc 之后，才能覆盖父级绑定。
    val fake = listOf("/x/stat:/proc/stat", "/x/uptime:/proc/uptime")
    val argv = layout().buildArgv(fakeProcBinds = fake, guestCommand = listOf("sh"), hasApex = false)
    val proc = indexOfPair(argv, "-b", "/proc")
    assertTrue(proc >= 0)
    assertEquals(
        listOf("-b", fake[0], "-b", fake[1]),
        argv.subList(proc + 2, proc + 6),
    )
  }

  @Test
  fun systemBindsAndFakeRootPresent() {
    val argv = layout().buildArgv(guestCommand = listOf("sh"), hasApex = false)
    assertTrue(indexOfPair(argv, "-b", "/dev") >= 0)
    assertTrue(indexOfPair(argv, "-b", "/sys") >= 0)
    assertTrue(indexOfPair(argv, "-b", "/system") >= 0)
    assertTrue("-0" in argv)
    assertTrue(indexOfPair(argv, "-v", "-1") >= 0)
  }

  @Test
  fun apexBoundOnlyWhenPresent() {
    val without = layout().buildArgv(guestCommand = listOf("sh"), hasApex = false)
    assertEquals(-1, indexOfPair(without, "-b", "/apex"))
    val with = layout().buildArgv(guestCommand = listOf("sh"), hasApex = true)
    assertTrue(indexOfPair(with, "-b", "/apex") >= 0)
  }

  @Test
  fun link2symlinkImmediatelyPrecedesGuestCommand() {
    val guest = listOf("/bin/bash", "-lc", "cd '/p' && echo hi")
    val argv =
        layout()
            .buildArgv(
                bindings = listOf(Binding.same("/storage/emulated/0/p")),
                workDir = "/root",
                guestCommand = guest,
                hasApex = true,
            )
    val link = argv.indexOf("--link2symlink")
    assertEquals(argv.size - guest.size - 1, link)
    // 整串 shell 命令作为一个元素传入，proot 不做 shell 解析。
    assertEquals(guest, argv.subList(link + 1, argv.size))
  }

  @Test
  fun bindingsAndWorkDirComeBeforeLink2symlink() {
    val argv =
        layout()
            .buildArgv(
                bindings = listOf(Binding("/host/a", "/root/workspace"), Binding.same("/sdcard/p")),
                workDir = "/root/workspace",
                guestCommand = listOf("sh"),
                hasApex = false,
            )
    val link = argv.indexOf("--link2symlink")
    val a = indexOfPair(argv, "-b", "/host/a:/root/workspace")
    val b = indexOfPair(argv, "-b", "/sdcard/p:/sdcard/p")
    val w = indexOfPair(argv, "-w", "/root/workspace")
    assertTrue(a in 0 until link)
    assertTrue(b in 0 until link)
    assertTrue(w in 0 until link)
    assertTrue("用户绑定排在系统绑定之后", a > indexOfPair(argv, "-b", "/system"))
  }

  @Test
  fun noWorkDirOptionWhenNull() {
    val argv = layout().buildArgv(guestCommand = listOf("sh"), hasApex = false)
    assertFalse("-w" in argv)
  }

  // ---------- 环境变量 ----------

  @Test
  fun buildEnvHasRequiredProotVariables() {
    val l = layout()
    val env = l.buildEnv()
    assertEquals(File(prootDir, "libproot-loader.so").absolutePath, env["PROOT_LOADER"])
    assertEquals(File(l.rootfs, "tmp").absolutePath, env["PROOT_TMP_DIR"])
    // 兼容库目录必须在最前：32 位 proot 要在这里找到运行期创建的 libtalloc.so.2 软链。
    val ldPath = env.getValue("LD_LIBRARY_PATH")
    assertTrue(
        "ldPath=$ldPath",
        ldPath.startsWith(File(l.linuxDir, ContainerHeal.COMPAT_LIB_DIR).absolutePath + ":"))
    assertTrue(
        "ldPath=$ldPath",
        ldPath.endsWith("${prootDir.absolutePath}:/system/lib64:/system/lib"))
    assertEquals("1", env["PROOT_DONT_SHARE_LIBANDROID_SHMEM"])
    assertEquals("/root", env["HOME"])
    assertEquals("/tmp", env["TMPDIR"])
    assertEquals("/etc/ssl/certs/ca-certificates.crt", env["SSL_CERT_FILE"])
    assertTrue(env.getValue("PATH").contains("/usr/bin"))
  }

  @Test
  fun ldLibraryPathUsesOnlyTheMatchingPlatformLibDir() {
    // 32 位进程的链接器不允许加载 /system/lib64 下的库；带上它会让 proot 选到 64 位
    // libc.so 然后启动失败（真机实测）。
    val ld32 = layout(is64Bit = false).buildEnv().getValue("LD_LIBRARY_PATH")
    assertTrue("ld32=$ld32", ld32.endsWith("${prootDir.absolutePath}:/system/lib"))
    assertFalse("ld32=$ld32", ld32.contains("/system/lib64"))

    val ld64 = layout(is64Bit = true).buildEnv().getValue("LD_LIBRARY_PATH")
    assertTrue("ld64=$ld64", ld64.endsWith("${prootDir.absolutePath}:/system/lib64:/system/lib"))
  }

  @Test
  fun loader32OnlyWhenFileExists() {
    assertNull(layout().buildEnv()["PROOT_LOADER_32"])
    touch(prootDir, "libproot-loader32.so")
    assertEquals(
        File(prootDir, "libproot-loader32.so").absolutePath,
        layout().buildEnv()["PROOT_LOADER_32"],
    )
  }

  @Test
  fun containerEnvironmentDropsInterferingHostVariables() {
    val host =
        mapOf(
            "LD_PRELOAD" to "/data/data/x/libtermux-exec.so",
            "TMP" to "/data/local/tmp",
            "TEMP" to "/data/local/tmp",
            "ANDROID_ROOT" to "/system",
            "PATH" to "/system/bin",
            "TMPDIR" to "/data/user/0/x/cache",
        )
    val env = layout().containerEnvironment(source = host)
    assertFalse("LD_PRELOAD" in env)
    assertFalse("TMP" in env)
    assertFalse("TEMP" in env)
    // 宿主的系统变量保留：proot 本身是 Android 程序，缺了会起不来。
    assertEquals("/system", env["ANDROID_ROOT"])
    // 容器变量覆盖宿主的同名变量。
    assertEquals(layout().buildEnv()["PATH"], env["PATH"])
    assertEquals("/tmp", env["TMPDIR"])
  }

  // ---------- 架构与安装判据 ----------

  @Test
  fun ubuntuAbiFollowsProcessBitness() {
    assertEquals("arm64", layout(is64Bit = true).ubuntuAbi)
    assertEquals("armhf", layout(is64Bit = false).ubuntuAbi)
  }

  @Test
  fun prootAvailabilityDoesNotRequireLoader32() {
    val l = layout(is64Bit = false)
    assertFalse(l.isProotAvailable)
    touch(prootDir, "libproot.so")
    touch(prootDir, "libproot-loader.so")
    assertTrue(l.isProotAvailable)
    touch(prootDir, "libtalloc.so")
    assertEquals(listOf("libandroid-shmem.so"), l.missingProotFiles())
  }

  @Test
  fun rootfsInstalledRequiresUsrBinAndMarker() {
    val l = layout()
    assertFalse(l.isRootfsInstalled)
    File(l.rootfs, "usr/bin").mkdirs()
    // 解压到一半（没有完成标记）不算已安装。
    assertFalse(l.isRootfsInstalled)
    File(l.rootfs, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
    assertTrue(l.isRootfsInstalled)
  }

  // ---------- 多 rootfs 与 PROOT_NO_SECCOMP ----------

  @Test
  fun defaultRootfsNameAndPerRootfsPaths() {
    val l = layout()
    assertEquals("ubuntu-${UbuntuBase.SERIES}", ProotLayout.DEFAULT_ROOTFS_NAME)
    assertEquals(ProotLayout.DEFAULT_ROOTFS_NAME, l.rootfsName)
    assertEquals(File(linuxDir, ProotLayout.DEFAULT_ROOTFS_NAME), l.rootfs)
    assertEquals(File(linuxDir, "${l.rootfsName}-staging"), l.stagingDir)
    assertEquals("${l.rootfsName}.tar.gz", l.archiveName)
    // 旧常量保留，兼容既有调用方。
    assertEquals("ubuntu-staging", ProotLayout.STAGING_NAME)

    // 旧的三个位置参数调用方式仍然有效，新参数取默认值。
    val legacy = ProotLayout(prootDir, linuxDir, true)
    assertEquals(ProotLayout.DEFAULT_ROOTFS_NAME, legacy.rootfsName)
    assertFalse(legacy.noSeccomp)
  }

  @Test
  fun customRootfsNameSelectsItsOwnRootfsStagingAndArchive() {
    val l = layout(rootfsName = "ubuntu-24.04-custom")
    assertEquals("ubuntu-24.04-custom", l.rootfsName)
    assertEquals(File(linuxDir, "ubuntu-24.04-custom"), l.rootfs)
    assertEquals(File(linuxDir, "ubuntu-24.04-custom-staging"), l.stagingDir)
    assertEquals("ubuntu-24.04-custom.tar.gz", l.archiveName)
    assertEquals(File(l.rootfs, "tmp").absolutePath, l.buildEnv()["PROOT_TMP_DIR"])

    // 安装判据按当前 rootfs 检查，不会误认默认 rootfs 的状态。
    val defaultLayout = layout()
    File(defaultLayout.rootfs, "usr/bin").mkdirs()
    File(defaultLayout.rootfs, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
    assertTrue(defaultLayout.isRootfsInstalled)
    assertFalse(l.isRootfsInstalled)

    File(l.rootfs, "usr/bin").mkdirs()
    File(l.rootfs, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
    assertTrue(l.isRootfsInstalled)
  }

  @Test
  fun noSeccompSetsEnvVariableAndContainerEnvironmentInheritsIt() {
    assertNull(layout(noSeccomp = false).buildEnv()["PROOT_NO_SECCOMP"])

    val l = layout(noSeccomp = true)
    assertEquals("1", l.buildEnv()["PROOT_NO_SECCOMP"])
    assertEquals(
        "1",
        l.containerEnvironment(source = mapOf("ANDROID_ROOT" to "/system"))["PROOT_NO_SECCOMP"],
    )
  }

  // ---------- 时区 ----------

  @Test
  fun timeZoneUsesIanaNameWhenZoneinfoPresent() {
    val l = layout()
    val zone = File(l.rootfs, "usr/share/zoneinfo/Asia/Shanghai")
    zone.parentFile!!.mkdirs()
    zone.writeText("")
    assertEquals("Asia/Shanghai", l.timeZoneName(zoneId = "Asia/Shanghai", offsetMs = 8 * 3_600_000))
  }

  @Test
  fun timeZoneFallsBackToPosixOffset() {
    val l = layout()
    // POSIX 写法的符号与直觉相反：东八区是 -8。
    assertEquals("<UTC+8>-8", l.timeZoneName(zoneId = "Asia/Shanghai", offsetMs = 8 * 3_600_000))
    assertEquals("<UTC-5>+5", l.timeZoneName(zoneId = "America/New_York", offsetMs = -5 * 3_600_000))
    assertEquals("<UTC+0>-0", l.timeZoneName(zoneId = "UTC", offsetMs = 0))
  }

  private fun indexOfPair(argv: List<String>, first: String, second: String): Int {
    for (i in 0 until argv.size - 1) {
      if (argv[i] == first && argv[i + 1] == second) {
        return i
      }
    }
    return -1
  }
}
