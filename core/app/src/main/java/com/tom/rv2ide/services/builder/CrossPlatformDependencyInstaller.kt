/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.services.builder

import com.tom.rv2ide.tooling.api.CrossPlatformProject
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.utils.flashSuccess
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 跨平台工程依赖的「无感」安装器：创建成功的 Flutter / RN 工程自动执行
 * `flutter pub get` / `npm install`，伴随项目初始化流程，用户不需要打开终端敲命令。
 *
 * <p><b>为什么在创建后立即装而不是等用户打开工程</b>：IDE 初始化（Tooling 同步）
 * 依赖 node_modules / .dart_tool —— RN 的 settings.gradle 第一行就
 * `includeBuild node_modules/@react-native/gradle-plugin`，没装依赖时同步直接
 * 失败，用户看到的是莫名其妙的「项目初始化失败」（PJA110 实测，2026-12-13）。
 * 创建完就装，用户切到编辑器时依赖已就绪（npm 约 40s，pub get 约 10s），
 * 首次同步直接成功。
 *
 * <p><b>npm 必须带 `--no-bin-links`</b>：共享存储（/storage/emulated/0）是 FUSE
 * 挂载，symlink 系统调用返回 ENOSYS——npm 在 node_modules/.bin 建链接必失败
 * （实测 `npm error ENOSYS: symlink`）。`--no-bin-links` 跳过 .bin 链接，
 * 683 个包 41 秒装完且 Gradle 同步/编译全通过；RN 构建链不消费 .bin
 * （metro/hermesc 由 gradle 直接以文件路径调用）。
 *
 * <p><b>失败可见但不阻断</b>：安装失败把**命令的退出码与尾部输出**闪条展示——
 * 用户能知道原因（断网/registry 超时等），工程照常打开，可手动重跑；
 * 依赖缺失的后果另由 [CrossPlatformBuildEnvironment.check] 在构建/运行时兜底提示。
 */
object CrossPlatformDependencyInstaller {

  private val log = LoggerFactory.getLogger(CrossPlatformDependencyInstaller::class.java)

  /** 每种安装的超时：npm 装 RN 全家桶实测约 40s，网络差时放宽到 10 分钟。 */
  private const val INSTALL_TIMEOUT_MS = 10 * 60_000L

  /** 失败提示里保留的命令尾部输出行数：够定位原因，又不刷屏。 */
  private const val TAIL_LINES = 6

  /**
   * 创建成功后按工程类型自动装依赖（幂等：已装的直接回调 true）。
   *
   * @param onDone 主线程回调（true=依赖已就绪——本来就没有或缺装完；
   *               false=装失败，工程仍可打开）
   */
  fun installAfterCreation(projectDir: File, onDone: (Boolean) -> Unit = {}) {
    CoroutineScope(Dispatchers.IO).launch {
      val project = CrossPlatformProject.resolve(projectDir)
      if (project.kind == CrossPlatformProject.Kind.ANDROID) {
        withContext(Dispatchers.Main) { onDone(true) }
        return@launch
      }
      if (!project.missingDependencies()) {
        withContext(Dispatchers.Main) { onDone(true) }
        return@launch
      }

      val flutterBin = File(com.tom.rv2ide.utils.FlutterMirror.sdkRoot(), "bin").absolutePath
      val prefix = com.tom.rv2ide.utils.Environment.PREFIX.absolutePath
      val (command, label) =
          when (project.kind) {
            CrossPlatformProject.Kind.FLUTTER ->
                "cd '${project.root.absolutePath}' && '$flutterBin/flutter' pub get" to "Flutter"
            CrossPlatformProject.Kind.REACT_NATIVE ->
                "cd '${project.root.absolutePath}' && " +
                    "npm install --no-audit --no-fund --no-bin-links " +
                    "--registry=https://registry.npmmirror.com" to "React Native"
            else -> {
              withContext(Dispatchers.Main) { onDone(true) }
              return@launch
            }
          }

      // flash* 内部不做线程切换（withActivity 只拿 Activity，不切主线程），而
      // Flashbar.construct 要 inflate 视图——**必须在主线程调**，IO 协程里直调
      // InflateException 杀进程（黑鲨实测：创建 Flutter 工程后必崩，堆栈在
      // CrossPlatformDependencyInstaller.kt 的 flashInfo，2026-12-13）。
      withContext(Dispatchers.Main) {
        flashInfo("正在为 $label 工程安装依赖（${project.root.name}），无需操作…")
      }
      val result = runInstall(command, prefix, flutterBin)
      withContext(Dispatchers.Main) {
        if (result.first) {
          flashSuccess("$label 依赖安装完成，可以构建了")
        } else {
          // 失败原因可见：退出码 + 命令尾部输出，用户不用猜。
          val tail = result.second.takeLast(400).replace("\n", " · ")
          flashError(
              "$label 依赖安装失败（${result.third}）：$tail。工程已创建，" +
                  "可稍后在终端重试：npm install / flutter pub get")
        }
        onDone(result.first)
      }
    }
  }

  /**
   * 用 Termux 的 bash 跑安装命令（与用户终端同一环境：PATH 带 node/npm/flutter）。
   *
   * @return (成功, 尾部输出, 失败摘要)
   */
  private suspend fun runInstall(
      command: String,
      prefix: String,
      flutterBin: String,
  ): Triple<Boolean, String, String> =
      withContext(Dispatchers.IO) {
        try {
          val bash = File(prefix, "bin/bash")
          if (!bash.isFile) {
            return@withContext Triple(false, "", "找不到 Termux bash")
          }
          val proc =
              ProcessBuilder(bash.absolutePath, "-c", command)
                  .apply {
                    environment()["HOME"] = com.tom.rv2ide.utils.Environment.HOME.absolutePath
                    environment()["PATH"] = "$flutterBin:$prefix/bin:${environment()["PATH"]}"
                    environment()["PUB_CACHE"] =
                        File(com.tom.rv2ide.utils.Environment.HOME, ".pub-cache").absolutePath
                    // TMPDIR 必须显式注入：App uid 无权建 /data/local/tmp，flutter/npm
                    // 都往 TMPDIR 写临时文件——缺了必失败（黑鲨实测：
                    // "Creation of temporary directory failed, path=/data/local/tmp
                    // errno=13"，flutter pub get exit=1，2026-12-13）。用户终端里
                    // 由 Termux 注入，ProcessBuilder 继承的 App 进程环境里没有。
                    environment()["TMPDIR"] = com.tom.rv2ide.utils.Environment.TMP_DIR.absolutePath
                    // npm 的缓存目录也放私有存储。
                    environment()["npm_config_cache"] =
                        File(com.tom.rv2ide.utils.Environment.HOME, ".npm").absolutePath
                  }
                  .redirectErrorStream(true)
                  .start()
          // 边读边丢（防输出撑爆管道阻塞），保留尾部
          val output = StringBuilder()
          val reader = proc.inputStream.bufferedReader()
          val finishJob =
              CoroutineScope(Dispatchers.IO).launch {
                try {
                  reader.forEachLine { line ->
                    output.appendLine(line)
                    if (output.length > 20_000) output.delete(0, output.length / 2)
                  }
                } catch (_: Exception) {}
              }
          val finished =
              proc.waitFor(INSTALL_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
          if (!finished) {
            proc.destroyForcibly()
            finishJob.cancel()
            return@withContext Triple(false, output.toString(), "超时（10 分钟）")
          }
          finishJob.cancel()
          val exit = proc.exitValue()
          if (exit != 0) log.warn("自动依赖安装失败 exit={}，输出尾部：{}", exit, output.takeLast(800))
          Triple(exit == 0, output.toString(), if (exit == 0) "" else "exit=$exit")
        } catch (e: Exception) {
          log.warn("自动依赖安装异常", e)
          Triple(false, "", e.message ?: "异常")
        }
      }
}
