/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.handlers.system

import android.content.Context
import com.tom.rv2ide.activities.IdeConfigurations.AcsCommandInterface
import com.tom.rv2ide.activities.IdeConfigurations.AcsProvider
import com.tom.rv2ide.activities.IdeConfigurations.getCpuArchitecture
import com.tom.rv2ide.handlers.system.installer.IPackageInstaller
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.ReleaseAssets
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用 ACS Provider（按渠道排序的镜像清单）安装 NDK / CMake。
 *
 * <p><b>为什么需要它</b>：SDK 管理器（[com.tom.rv2ide.handlers.system.installer.SdkManagerInstaller]）
 * 走官方 `sdkmanager` + `dl.google.com`，仓库地址不可注入；国内下载失败时没有换源点。
 * 而镜像清单（GitHub/Gitee，见 [AcsProvider.getManifestUrl]）里已有 `android-native-kit`
 * （NDK）与 `android-cmake` 的分卷包，IDE 配置页通过 [AcsProvider] 已经在用同一条链路。
 * 这里把它做成非 UI 函数，供 SDK 管理器在 sdkmanager 失败后兜底。
 *
 * <p><b>布局对齐</b>：资产解压后是单个顶层目录（如 `android-ndk-r28`），重命名成
 * `<version>` 后即与 sdkmanager 的 `$SDK/ndk/<version>` 一致。
 */
object AcsSdkPackageInstaller {

  /** SDK 组件 id → ACS 清单里的包 id。 */
  private val ACS_PACKAGE_IDS = mapOf("ndk" to "android-native-kit", "cmake" to "android-cmake")

  /**
   * @return true 表示安装完成且目标目录已就位
   */
  suspend fun install(
      context: Context,
      componentId: String,
      version: String,
      onOutput: (String) -> Unit,
  ): Boolean =
      withContext(Dispatchers.IO) {
        val packageId = ACS_PACKAGE_IDS[componentId] ?: return@withContext false
        val architecture =
            when (getCpuArchitecture()) {
              "armeabi-v7a" -> AcsCommandInterface.Architecture.ARM_V7A
              "arm64-v8a" -> AcsCommandInterface.Architecture.ARM64_V8A
              "x86_64" -> AcsCommandInterface.Architecture.X86_64
              else -> {
                onOutput("[ACS] 不支持的架构：${getCpuArchitecture()}")
                return@withContext false
              }
            }

        try {
          onOutput("[ACS] 读取 $packageId $version 的包信息…")
          val filenameResult =
              AcsCommandInterface.getPackageField(
                  manifestUrl = AcsProvider.getManifestUrl(),
                  architecture = architecture,
                  packageId = packageId,
                  field = AcsCommandInterface.ManifestField.FILENAME,
                  version = version,
              )
          if (!filenameResult.success) {
            onOutput("[ACS] 获取文件名失败：${filenameResult.errorOutput}")
            return@withContext false
          }
          val filename = filenameResult.output.trim()
          if (filename.isEmpty()) {
            onOutput("[ACS] 清单未提供文件名")
            return@withContext false
          }

          onOutput("[ACS] 从镜像下载 $filename…")
          // 下载过程的源信息送进安装日志（此前只有这一行「从镜像下载…」，下载 90MB 的
          // NDK 分卷时用户看不到任何进度——实机验证时被点名「显示的步骤太少」）。
          // 计时从第一次回调开始：acsRunner 前还有探测与清单拉取，算进速度会偏小。
          var downloadStart = 0L
          var lastLineAt = 0L
          val downloadResult =
              AcsProvider.acsRunner(
                  packageId, version, architecture,
              ) { bytes, total ->
                val now = System.currentTimeMillis()
                if (downloadStart == 0L) downloadStart = now
                if (now - lastLineAt < 3000) return@acsRunner
                lastLineAt = now
                val elapsedSec = ((now - downloadStart).coerceAtLeast(1)) / 1000.0
                val speed = bytes / elapsedSec
                val remain =
                    if (total > 0 && speed > 0)
                        " · 剩余约 ${ReleaseAssets.durationText(((total - bytes) / speed).toLong())}"
                    else ""
                val percent = if (total > 0) " · ${bytes * 100 / total}%" else ""
                onOutput(
                    "  已下载 ${ReleaseAssets.sizeText(bytes)}" +
                        (if (total > 0) " / ${ReleaseAssets.sizeText(total)}" else "") +
                        "$percent · ${ReleaseAssets.sizeText(speed.toLong())}/s$remain")
              }
          if (!downloadResult.output.contains("successfully", ignoreCase = true)) {
            onOutput("[ACS] 下载失败：${downloadResult.output} ${downloadResult.errorOutput}")
            return@withContext false
          }

          val targetParent = File(Environment.HOME, "android-sdk/$componentId")
          val archive = File(File(Environment.HOME, "acs"), filename)
          if (!archive.isFile) {
            onOutput("[ACS] 下载文件不存在：${archive.absolutePath}")
            return@withContext false
          }

          // 解压到独立 staging 目录，成功后原子挪到 $SDK/<component>/<version>。
          //
          // <p><b>为什么不能直接解压到 [targetParent]</b>：那里常驻着已装的其他版本
          // （如 `ndk/30.0.16138531`），解压出的 `android-ndk-r31-beta1` 与它并列后
          // 「只有一个子目录才重命名」的旧判定直接失效——目录留在原名，
          // 最后一步报「安装后未找到目标目录」（PJA110 实测，2026-12-12）。
          // staging + 显式找解压产物，与目标目录的既有内容无关。
          val staging =
              File(Environment.TMP_DIR, "acs-install-${componentId}-${version}")
          staging.deleteRecursively()
          if (!staging.mkdirs()) {
            onOutput("[ACS] 无法创建临时目录：${staging.absolutePath}")
            return@withContext false
          }
          onOutput("[ACS] 解压 $filename…")
          try {
            IPackageInstaller().extractXzArchive(archive.absolutePath, staging.absolutePath)
            // 解压产物是单个顶层目录（android-ndk-r31-beta1 / cmake-*）；
            // staging 是我们刚建的空目录，只可能有一个，直接取第一个。
            val extracted =
                staging.listFiles()?.singleOrNull { it.isDirectory }
                    ?: run {
                      onOutput("[ACS] 解压产物缺少顶层目录：${staging.absolutePath}")
                      return@withContext false
                    }
            targetParent.mkdirs()
            val target = File(targetParent, version)
            // 先挪入再清旧：先删旧版本再 rename 的话，rename 失败（跨设备/权限）
            // 会把用户已装的版本也一起丢掉（审查发现）。挪到带 -new 后缀的临时名，
            // 成功后再原子替换。
            val incoming = File(targetParent, "$version.acs-incoming")
            incoming.deleteRecursively()
            if (!extracted.renameTo(incoming)) {
              onOutput("[ACS] 安装失败：无法移入 ${incoming.absolutePath}")
              return@withContext false
            }
            if (target.exists()) {
              // 目标已存在（上次装过/装到一半）：替换而不是报错，保证幂等重装。
              // 此时新版本已在 incoming 就位，删旧失败也不会丢数据。
              target.deleteRecursively()
            }
            if (!incoming.renameTo(target)) {
              onOutput("[ACS] 安装失败：无法就位 ${target.absolutePath}")
              return@withContext false
            }
          } finally {
            staging.deleteRecursively()
          }

          val installed = File(targetParent, version).isDirectory
          onOutput(if (installed) "[ACS] 安装完成：$componentId $version" else "[ACS] 安装后未找到目标目录")
          installed
        } catch (e: Exception) {
          onOutput("[ACS] 安装异常：${e.message}")
          false
        }
      }
}