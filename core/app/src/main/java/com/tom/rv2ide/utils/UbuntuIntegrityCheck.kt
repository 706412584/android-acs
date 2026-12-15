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

import android.content.Context
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.ProotResult
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** 一项完整性检查结果。 */
data class CheckResult(val item: String, val ok: Boolean, val detail: String)

/**
 * Ubuntu rootfs 完整性检查：目录结构、marker、符号链接、证书、DNS、dpkg 状态、apt 密钥环，
 * 以及可选的容器内命令检查（`dpkg --audit` / `apt-get check`）。
 *
 * <p>文件系统部分（[verifyFiles]）是纯函数，可在临时目录上单测；容器命令检查失败时
 * 优雅降级为一条失败/跳过结果，不抛异常。
 */
object UbuntuIntegrityCheck {

  @JvmStatic
  @JvmOverloads
  fun verify(
      context: Context,
      rootfsName: String = UbuntuRootfsRegistry.activeRootfsName(context),
  ): List<CheckResult> {
    if (!UbuntuRootfsRegistry.isValidRootfsName(rootfsName)) {
      return listOf(CheckResult("rootfs", false, "rootfs 名称不合法：$rootfsName"))
    }
    val rootfs = File(UbuntuRootfsRegistry.linuxDir(context), rootfsName)
    val results = verifyFiles(rootfs).toMutableList()
    val container =
        LinuxContainer(context, null, rootfsName, UbuntuRuntimeOptions.noSeccomp(context))
    if (!container.isProotAvailable) {
      results += CheckResult("container-commands", true, "跳过：当前安装包不含 proot")
      return results
    }
    if (!container.isRootfsInstalled) {
      results += CheckResult("container-commands", true, "跳过：Ubuntu 环境未安装")
      return results
    }
    val hasDpkg = File(rootfs, "usr/bin/dpkg").isFile || File(rootfs, "bin/dpkg").isFile
    val hasAptGet = File(rootfs, "usr/bin/apt-get").isFile || File(rootfs, "bin/apt-get").isFile
    if (!hasDpkg && !hasAptGet) {
      results += CheckResult("container-commands", true, "未检测到 apt/dpkg，跳过容器命令检查")
      return results
    }
    if (hasDpkg) {
      results += runCommandCheck("dpkg-audit", emptyStdoutOnly = true) {
        container.run(command = container.shellCommand("dpkg --audit"), timeoutMs = 20_000L)
      }
    } else {
      results += CheckResult("dpkg-audit", true, "未检测到 dpkg，跳过")
    }
    if (hasAptGet) {
      results += runCommandCheck("apt-get-check", emptyStdoutOnly = false) {
        container.run(command = container.shellCommand("apt-get check"), timeoutMs = 30_000L)
      }
    } else {
      results += CheckResult("apt-get-check", true, "未检测到 apt-get，跳过")
    }
    return results
  }

  private fun runCommandCheck(
      item: String,
      emptyStdoutOnly: Boolean,
      block: () -> ProotResult,
  ): CheckResult {
    return try {
      val result = block()
      val out = result.stdout.trim()
      val err = result.stderr.trim()
      val failure = result.failure
      when {
        failure != null -> CheckResult(item, false, failure)
        result.timedOut -> CheckResult(item, false, "执行超时")
        result.cancelled -> CheckResult(item, false, "已取消")
        else -> {
          val ok = result.exitCode == 0 && (!emptyStdoutOnly || out.isEmpty())
          val text =
              buildString {
                if (out.isNotEmpty()) append(out)
                if (err.isNotEmpty()) {
                  if (isNotEmpty()) append('\n')
                  append(err)
                }
                if (isEmpty()) append(if (ok) "正常" else "退出码 ${result.exitCode}")
              }.take(500)
          CheckResult(item, ok, text)
        }
      }
    } catch (e: Throwable) {
      CheckResult(item, false, "执行失败：${e.message ?: e.javaClass.simpleName}")
    }
  }

  /** 纯文件系统检查（无需 Context）。 */
  @JvmStatic
  fun verifyFiles(rootfs: File): List<CheckResult> {
    val results = ArrayList<CheckResult>()
    val dirOk = rootfs.isDirectory && !Files.isSymbolicLink(rootfs.toPath())
    results +=
        CheckResult(
            "rootfs",
            dirOk,
            if (dirOk) rootfs.absolutePath else "rootfs 目录不存在：${rootfs.absolutePath}",
        )

    val marker = File(rootfs, ProotLayout.MARKER)
    val markerOk = marker.isFile && marker.canRead()
    results +=
        CheckResult(
            "marker",
            markerOk,
            if (markerOk) {
              val content = runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrDefault("")
              if (content.isEmpty()) ProotLayout.MARKER else "${ProotLayout.MARKER}（$content）"
            } else {
              "缺少安装标记 ${ProotLayout.MARKER}"
            },
        )

    val usrBin = File(rootfs, "usr/bin")
    val usrBinOk = usrBin.isDirectory
    results +=
        CheckResult(
            "usr-bin",
            usrBinOk,
            if (usrBinOk) "usr/bin 存在" else "缺少 usr/bin 目录",
        )

    val osReleaseFile = File(rootfs, "etc/os-release")
    val osReleaseText =
        runCatching {
              if (osReleaseFile.isFile && osReleaseFile.canRead()) {
                osReleaseFile.readText(Charsets.UTF_8)
              } else {
                ""
              }
            }
            .getOrDefault("")
    val osReleaseOk = osReleaseFile.isFile && osReleaseFile.canRead() && osReleaseText.isNotBlank()
    results +=
        CheckResult(
            "os-release",
            osReleaseOk,
            if (osReleaseOk) {
              val fields = UbuntuRootfsRegistry.parseOsRelease(osReleaseText)
              val id = fields["ID"].orEmpty()
              val ver = fields["VERSION_ID"].orEmpty()
              if (id.isNotEmpty() || ver.isNotEmpty()) "$id $ver".trim() else "etc/os-release 存在"
            } else {
              "缺少或无法读取 etc/os-release"
            },
        )

    // Debian/Ubuntu 的 /bin 必须是指向 usr/bin 的符号链接
    val osFields =
        UbuntuRootfsRegistry.parseOsRelease(
            osReleaseText.ifBlank { UbuntuRootfsRegistry.readOsReleaseText(rootfs).orEmpty() })
    val distroId = osFields["ID"]?.trim()?.lowercase(Locale.US).orEmpty()
    val idLike = osFields["ID_LIKE"]?.trim()?.lowercase(Locale.US).orEmpty()
    val debianFamily =
        distroId == "ubuntu" ||
            distroId == "debian" ||
            idLike.split(' ', ',').any { it == "ubuntu" || it == "debian" }
    if (debianFamily) {
      val bin = File(rootfs, "bin")
      val isLink = Files.isSymbolicLink(bin.toPath())
      val target = if (isLink) runCatching { Files.readSymbolicLink(bin.toPath()).toString() }.getOrDefault("") else ""
      results +=
          CheckResult(
              "bin-symlink",
              isLink,
              if (isLink) "bin -> $target" else "Debian/Ubuntu rootfs 的 /bin 应为符号链接",
          )
    } else {
      results +=
          CheckResult(
              "bin-symlink",
              true,
              "非 Debian/Ubuntu（${distroId.ifEmpty { "unknown" }}），跳过",
          )
    }

    val ca1 = File(rootfs, "etc/ssl/certs/ca-certificates.crt")
    val ca2 = File(rootfs, "usr/lib/ssl/cert.pem")
    val caOk =
        (ca1.isFile && ca1.canRead() && ca1.length() > 0L) ||
            (ca2.isFile && ca2.canRead() && ca2.length() > 0L)
    results +=
        CheckResult(
            "ca-certificates",
            caOk,
            when {
              caOk && ca1.isFile -> "etc/ssl/certs/ca-certificates.crt"
              caOk -> "usr/lib/ssl/cert.pem"
              else -> "缺少 CA 证书包（ca-certificates.crt / cert.pem）"
            },
        )

    val resolv = File(rootfs, "etc/resolv.conf")
    val resolvText =
        runCatching {
              if (resolv.isFile && resolv.canRead()) resolv.readText(Charsets.UTF_8) else ""
            }
            .getOrDefault("")
    val hasNameserver =
        resolvText.lineSequence().any { it.trim().startsWith("nameserver", ignoreCase = true) }
    val resolvOk = resolv.isFile && resolv.canRead() && hasNameserver
    results +=
        CheckResult(
            "resolv-conf",
            resolvOk,
            when {
              resolvOk -> "nameserver 已配置"
              !resolv.isFile -> "缺少 etc/resolv.conf"
              !hasNameserver -> "etc/resolv.conf 没有 nameserver"
              else -> "etc/resolv.conf 不可读"
            },
        )

    val aptExists =
        File(rootfs, "usr/bin/apt-get").isFile || File(rootfs, "usr/bin/apt").isFile
    val dpkgStatus = File(rootfs, "var/lib/dpkg/status")
    if (aptExists) {
      val statusOk = dpkgStatus.isFile && dpkgStatus.length() > 0L
      results +=
          CheckResult(
              "dpkg-status",
              statusOk,
              if (statusOk) "${dpkgStatus.length()} bytes" else "var/lib/dpkg/status 缺失或为空",
          )
    } else {
      results += CheckResult("dpkg-status", true, "未检测到 apt，跳过")
    }

    if (aptExists) {
      val trustedDir = File(rootfs, "etc/apt/trusted.gpg.d")
      val keyring = File(rootfs, "usr/share/keyrings/ubuntu-archive-keyring.gpg")
      val trustedOk =
          trustedDir.isDirectory &&
              trustedDir.listFiles()?.any { it.isFile && it.length() > 0L } == true
      val keyringOk = keyring.isFile && keyring.length() > 0L
      val keyringPresent = trustedOk || keyringOk
      results +=
          CheckResult(
              "apt-keyring",
              keyringPresent,
              when {
                keyringOk -> "usr/share/keyrings/ubuntu-archive-keyring.gpg"
                trustedOk -> "etc/apt/trusted.gpg.d"
                else -> "缺少 apt 签名密钥环（trusted.gpg.d / ubuntu-archive-keyring.gpg）"
              },
          )
    } else {
      results += CheckResult("apt-keyring", true, "未检测到 apt，跳过")
    }
    return results
  }
}
