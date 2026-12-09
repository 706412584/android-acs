/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.utils

import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * C/C++ 语言服务器（clang / clangd）的 Gitee 镜像兜底。
 *
 * <p><b>为什么需要</b>：clangd 由 Termux apt 安装，源写死在国内 GitLab
 * （`acs-packages-*.gitlab.io`）。源不可达时 apt 只能报网络错误，没有任何换源手段。
 * Gitee 上已镜像了 `clang` 及其运行所需的依赖 deb。
 *
 * <p><b>包含哪些包</b>：clang 的 apt 依赖链是
 * `clang → libcompiler-rt, lld, llvm, ndk-sysroot, libllvm`。
 * 这里镜像除 `ndk-sysroot` 外的全部实体包——`ndk-sysroot` 只提供头文件，且与已装包的
 * 头文件路径冲突（`Clang.kt` 有实测记录），缺它不影响 `clang`/`clangd` 二进制运行。
 *
 * <p><b>为什么是 dpkg 而不是 apt</b>：apt 仍会去连同一个源；`dpkg -i` 只处理本地文件，
 * 依赖缺失时会明确报出来。装好后由调用方按 `$PREFIX/bin/clang` 与 `clangd` 复核。
 */
object ClangMirror {

  private const val RELEASE_BASE =
      "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/releases/download/clang-debs-v1"

  private const val CONNECT_TIMEOUT_MS = 15_000
  private const val READ_TIMEOUT_MS = 120_000
  private const val DPKG_TIMEOUT_MS = 10 * 60 * 1000L

  /**
   * 按依赖从底层到顶层排列，dpkg 会按此顺序解包/配置。
   *
   * <p>`libffi`/`libxml2` 是 libLLVM 的运行时依赖：缺了它们 clang/clangd 能解包，
   * 但启动时报 `CANNOT LINK EXECUTABLE "clang": library "libffi.so" not found`。
   * 此前清单漏了这两个包，导致「装完仍不可用」。
   */
  private val PACKAGES =
      listOf(
          Deb("libffi_3.8.2_aarch64.deb", "3676c5fc9f20c62374eb8ee2cd1c50258093c7e4bc0903b595ee4e25b7d1a1f6"),
          Deb("libxml2_2.15.4-1_aarch64.deb", "d12d8c168bdd2754ceaafbee24e149a16c152789f38b51662fdf0f0350c86715"),
          Deb("libcompiler-rt_21.1.8-3_aarch64.deb", "265ef54a601260b897412466ae5d0f7fda06f2fe31fd98ed01488a61d9dee76d"),
          Deb("libllvm_21.1.8-3_aarch64.deb", "e9fa5beed258d97d2d3c57a83cda6a90d8acd50081b76ec6a391367e0949d8c2"),
          Deb("llvm_21.1.8-3_aarch64.deb", "4c3290b660f3c14d10f6ff6e58ef17d7bf2908009f2f9136ec904cbba145c173"),
          Deb("lld_21.1.8-3_aarch64.deb", "3acfbecb41a6815ee0da7f69b1ca0a6fc6413a7b6010e796fb8f95206c562e4f"),
          Deb("clang_21.1.8-3_aarch64.deb", "a62098d7378db0e14d12b166a2c24a75d9ab87e88469d14ddd022f9106c2ec08"),
      )

  private data class Deb(val fileName: String, val sha256: String)

  /** 镜像只提供 aarch64 包。 */
  fun isAvailable(): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"

  /**
   * 下载、逐个校验并 dpkg 安装全部 deb。
   *
   * @return `$PREFIX/bin/clang` 与 `clangd` 都已存在
   */
  fun install(onOutput: (String) -> Unit): Boolean {
    if (!isAvailable()) {
      onOutput("[镜像] 仅提供 aarch64 包，当前设备架构不受支持。")
      return false
    }
    val workDir = File(Environment.HOME, "acs/clang-mirror").apply { mkdirs() }

    val debs = mutableListOf<File>()
    for (pkg in PACKAGES) {
      val dest = File(workDir, pkg.fileName)
      dest.delete()
      onOutput("[镜像] 下载 ${pkg.fileName}…")
      if (!download(pkg.fileName, dest)) {
        dest.delete()
        onOutput("[镜像] 下载失败：${pkg.fileName}")
        return false
      }
      val actual = sha256(dest)
      if (!actual.equals(pkg.sha256, ignoreCase = true)) {
        dest.delete()
        onOutput("[镜像] 校验失败：${pkg.fileName}\n  期望 ${pkg.sha256}\n  实际 $actual")
        return false
      }
      debs += dest
    }

    onOutput("[镜像] 校验通过，安装 ${debs.size} 个 deb…")
    val dpkgOk = runDpkg(debs, onOutput)
    if (!dpkgOk) {
      // clang 依赖 ndk-sysroot（本镜像刻意不装：它与 openssl 头文件冲突）。
      // dpkg 因「未满足依赖」返回非 0 是预期情况，但不能据此判定失败——
      // 只要二进制已解包出来就能用；真正判据是下面的文件检查。
      onOutput("[镜像] dpkg 返回非 0（常见原因是 ndk-sysroot 依赖缺失），继续检查 clang/clangd…")
    }

    val clang = File(Environment.BIN_DIR, "clang")
    val clangd = File(Environment.BIN_DIR, "clangd")
    val ok = clang.exists() && clangd.exists()
    if (ok) {
      debs.forEach { it.delete() }
      onOutput("[镜像] clang/clangd 安装完成。")
    } else {
      onOutput("[镜像] dpkg 处理后 clang/clangd 仍未出现在 ${Environment.BIN_DIR.absolutePath}。")
    }
    return ok
  }

  private fun download(fileName: String, dest: File): Boolean {
    // 仅 android-acs-mirror 单源：旧 GitLab 自举源上的 libffi/libxml2 是旧前缀
    // （com.tom.rv2ide）产物，装进本应用会 Permission denied，不能作回退。
    val ok = downloadFrom("$RELEASE_BASE/$fileName", dest)
    if (!ok) dest.delete()
    return ok
  }

  private fun downloadFrom(url: String, dest: File): Boolean {
    var connection: HttpURLConnection? = null
    try {
      connection = URL(url).openConnection() as HttpURLConnection
      connection.connectTimeout = CONNECT_TIMEOUT_MS
      connection.readTimeout = READ_TIMEOUT_MS
      if (connection.responseCode !in 200..299) {
        return false
      }
      connection.inputStream.use { input ->
        FileOutputStream(dest).use { output ->
          val buffer = ByteArray(8192)
          while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            output.write(buffer, 0, n)
          }
        }
      }
      return dest.isFile && dest.length() > 0L
    } catch (_: Exception) {
      return false
    } finally {
      connection?.disconnect()
    }
  }

  private fun runDpkg(debs: List<File>, onOutput: (String) -> Unit): Boolean {
    val prefix = Environment.PREFIX.absolutePath
    val files = debs.joinToString(" ") { "'${it.absolutePath}'" }
    val packageNames = debs.joinToString(" ") { it.name.substringBefore('_') }
    // 用 --unpack 而不是 -i：dpkg -i 对「已 unpack 但文件被删」的同版本包会跳过解包，
    // 于是 clang/clangd 永远不回来（实测：手动删掉二进制后重装仍报 not found）。
    // --unpack 强制重新提取；configure 用 --force-depends 兜住 ndk-sysroot 缺失。
    val script =
        "export PREFIX='$prefix'; " +
            "export PATH=\"\$PREFIX/bin:\$PATH\"; " +
            "export LD_LIBRARY_PATH=\"\$PREFIX/lib\"; " +
            "export HOME='${Environment.HOME.absolutePath}'; " +
            "export DEBIAN_FRONTEND=noninteractive; " +
            "dpkg --unpack --force-overwrite --force-depends $files 2>&1; " +
            "dpkg --configure --force-depends $packageNames 2>&1"
    return try {
      val pb = ProcessBuilder("/system/bin/sh", "-c", script)
      pb.redirectErrorStream(true)
      val process = pb.start()
      val reader =
          Thread {
            try {
              process.inputStream.bufferedReader().useLines { lines -> lines.forEach { onOutput(it) } }
            } catch (_: Exception) {
              // 进程被强杀时读取会抛，忽略：退出码已表达失败。
            }
          }
      reader.start()
      if (!process.waitFor(DPKG_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
        process.destroyForcibly()
        onOutput("[镜像] dpkg 超时（${DPKG_TIMEOUT_MS / 1000}s），已终止。")
        return false
      }
      reader.join(2000)
      process.exitValue() == 0
    } catch (e: Exception) {
      onOutput("[镜像] 无法执行 dpkg：${e.message}")
      false
    }
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(8192)
      while (true) {
        val n = input.read(buffer)
        if (n <= 0) break
        digest.update(buffer, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}