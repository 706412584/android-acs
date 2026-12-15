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
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.flashError
import com.tom.rv2ide.utils.flashInfo
import com.tom.rv2ide.utils.flashSuccess
import com.tom.rv2ide.utils.FlutterMirror
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * 跨平台工程依赖的「无感」安装器：创建成功的 Flutter / RN 工程自动执行
 * `flutter pub get` / `npm install`，伴随项目初始化流程，用户不需要打开终端敲命令。
 *
 * <p><b>为什么在创建后立即装</b>：IDE 初始化（Tooling 同步）依赖
 * node_modules / .dart_tool——RN 的 settings.gradle 第一行就 includeBuild
 * node_modules/@react-native/gradle-plugin，缺依赖时同步直接失败（PJA110 实测，
 * 2026-12-13）。安装与打开**并行**：工程照常进编辑器，安装完成后 [onReady] 触发
 * 一次 re-sync——首次同步若因依赖未就绪失败，装完自动恢复，用户无感。
 *
 * <p><b>npm 必须带 `--no-bin-links`</b>：共享存储（/storage/emulated/0）是 FUSE
 * 挂载，symlink 系统调用返回 ENOSYS（实测 `npm error ENOSYS: symlink`）。
 * `--no-bin-links` 跳过 .bin 链接，683 包 41s 装完且 Gradle 同步/构建全通过。
 *
 * <p><b>失败可见</b>：完整输出落盘到 `<工程>/.acs/dependency-install.log`，
 * 闪条带退出码 + 日志路径（不刷屏）；日志跨进程死亡留存，随时可查原因。
 */
object CrossPlatformDependencyInstaller {

  private val log = LoggerFactory.getLogger(CrossPlatformDependencyInstaller::class.java)

  /** npm 装 RN 全家桶实测约 40s；网络差放宽到 10 分钟。 */
  private const val INSTALL_TIMEOUT_MS = 10 * 60_000L

  /**
   * 跨工程并发闸：同一时间只允许一个安装流程（创建期 / 打开期 / 弹窗兜底共用）。
   * `flutter pub get` / `npm install` 同时跑同一工程会互相覆盖 .dart_tool /
   * node_modules，实测出现半成品状态。第二路进来直接走 onReady（不等待——
   * 在跑的那一路装完会自己触发 re-sync）。
   */
  private val installing = java.util.concurrent.atomic.AtomicBoolean(false)

  /** 本进程已自动尝试过的工程（成功/失败都算）——防止打开期每次 rebind 重试。 */
  private val attempted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  /**
   * 打开工程后的**无感**依赖修复（存量工程入口）。
   *
   * <p>与 [installAfterCreation] 的区别：不弹任何提示的创建期流程不同，这里给
   * 一条闪条（「正在拉取依赖，完成后自动同步」），失败也只落日志不再打扰；
   * 同一工程本进程只自动尝试一次——失败后用户主动点构建/安装（弹窗路径）仍可重试。
   *
   * <p>调用方：编辑器 `initializeProject`（fire-and-forget，不阻塞同步）。
   */
  fun ensureOnOpen(projectDir: File, onReady: () -> Unit = {}) {
    CoroutineScope(Dispatchers.IO).launch {
      val project = runCatching { CrossPlatformProject.resolve(projectDir) }.getOrNull()
          ?: return@launch
      if (project.kind == CrossPlatformProject.Kind.ANDROID) return@launch
      if (!project.missingDependencies()) {
        withContext(Dispatchers.Main) { onReady() }
        return@launch
      }
      if (!attempted.add(projectDir.absolutePath)) return@launch
      if (!installing.compareAndSet(false, true)) {
        withContext(Dispatchers.Main) { onReady() }
        return@launch
      }
      try {
        // 闪条提示「正在安装」（与创建期同文案）：无感≠不可见，用户至少知道
        // 构建前在等什么；installInternal 成功后另有「依赖安装完成」闪条。
        notifyProgress(project, if (project.kind == CrossPlatformProject.Kind.FLUTTER) "Flutter" else "React Native")
        installInternal(project, projectDir, onReady)
      } finally {
        installing.set(false)
      }
    }
  }

  /**
   * 创建成功后按工程类型自动装依赖（幂等）。
   *
   * @param onReady 主线程回调：依赖就绪（本来就有 / 装成功 / 装失败但工程可用）后触发。
   *   调用方用它做 re-sync——首次同步在依赖未就绪时失败的场景，装完自动恢复。
   */
  fun installAfterCreation(projectDir: File, onReady: () -> Unit = {}) {
    CoroutineScope(Dispatchers.IO).launch {
      val project = CrossPlatformProject.resolve(projectDir)
      if (project.kind == CrossPlatformProject.Kind.ANDROID) {
        withContext(Dispatchers.Main) { onReady() }
        return@launch
      }
      if (!project.missingDependencies()) {
        withContext(Dispatchers.Main) { onReady() }
        return@launch
      }
      // 与打开期/弹窗期互斥（见 [installing] 的说明）；抢不到锁就不等——在跑的
      // 那一路装完会触发 onReady 链。
      if (!installing.compareAndSet(false, true)) {
        withContext(Dispatchers.Main) { onReady() }
        return@launch
      }
      try {
        installInternal(project, projectDir, onReady)
      } finally {
        installing.set(false)
      }
    }
  }

  /**
   * 安装主体（IO 线程、已持 [installing] 锁）。创建期与打开期共用：前置检查 →
   * 执行 → 复核 → 主线程通知（成功/失败文案 + onReady）。
   */
  private suspend fun installInternal(
      project: CrossPlatformProject,
      projectDir: File,
      onReady: () -> Unit,
  ) {
    // ---- 前置检查（m5）：给行动式文案，而不是让用户面对 exit=127 ----
    val (command, label) =
        when (project.kind) {
          CrossPlatformProject.Kind.FLUTTER -> {
            if (!FlutterMirror.isInstalled()) {
              notify(
                  project,
                  success = false,
                  summary =
                      "Flutter SDK 未安装，依赖装不了。请到「构建环境 → 工具链」安装 " +
                          "Flutter SDK 后，在终端执行 flutter pub get。")
              withContext(Dispatchers.Main) { onReady() }
              return
            }
            installCommandFlutter(project) to "Flutter"
          }
          CrossPlatformProject.Kind.REACT_NATIVE -> {
            val node = File(Environment.PREFIX, "bin/node")
            if (!node.canExecute()) {
              notify(
                  project,
                  success = false,
                  summary =
                      "Node.js 未安装，RN 依赖装不了。请先在「构建环境」安装 Node.js，" +
                          "再在工程根执行 npm install --no-bin-links。")
              withContext(Dispatchers.Main) { onReady() }
              return
            }
            installCommandNpm(project) to "React Native"
          }
          else -> {
            withContext(Dispatchers.Main) { onReady() }
            return
          }
        }

    writeLog(project, "=== $label 自动依赖安装 ${java.time.LocalDateTime.now()} ===")
    val result = runInstall(command, project)
    // ---- 成功后复核（m4）：退出码 0 不代表依赖就绪（被杀/OOM/部分写入）----
    val verified = result.first && !project.missingDependencies()
    if (verified) {
      writeLog(project, "=== 安装成功 ===")
    } else {
      writeLog(project, result.second)
      writeLog(project, "=== 安装失败 exit=${result.third} ===")
    }
    withContext(Dispatchers.Main) {
      if (verified) {
        flash("依赖安装完成（$label），项目可用")
      } else {
        val retry =
            if (project.kind == CrossPlatformProject.Kind.REACT_NATIVE &&
                inSharedStorage(project)) {
              "npm install --no-bin-links --registry=https://registry.npmmirror.com"
            } else if (project.kind == CrossPlatformProject.Kind.REACT_NATIVE) {
              "npm install"
            } else {
              "flutter pub get"
            }
        flash(
            "$label 依赖未就绪（详情见 ${logFile(project).path}）。" +
                "可在终端执行：$retry")
      }
      onReady()
    }
  }

  // ---- 命令构造（M3：参数数组，无 shell 拼接——路径/名字里的特殊字符不可注入）----

  /**
   * 弹窗就地修复：为**存量** Flutter 工程跑 `flutter pub get`（预检发现缺
   * `.dart_tool` 时由 [MissingToolDialog] 调用）。与创建期安装共用命令构造、
   * 环境注入与超时；输出写同一份 `.acs/dependency-install.log`。
   *
   * @param onLine 进度回调（IO 线程）；弹窗把每行透传给进度区
   * @return true=装好且复核通过（.dart_tool 就位）
   */
  suspend fun installFlutterDeps(
      projectRoot: File,
      onLine: (String) -> Unit = {},
  ): Boolean {
    val project = CrossPlatformProject.resolve(projectRoot)
    if (project.kind != CrossPlatformProject.Kind.FLUTTER) return false
    if (!project.missingDependencies()) return true
    if (!FlutterMirror.isInstalled()) return false
    // 弹窗兜底也要过并发闸（与创建期/打开期互斥）。抢不到锁=打开期已在装，
    // 弹窗提示「正在安装中」比两条 pub get 并发跑安全（覆盖 .dart_tool 半成品）。
    if (!installing.compareAndSet(false, true)) {
      writeLog(project, "=== 弹窗修复跳过：另一路安装进行中 ===")
      return false
    }
    try {
      writeLog(project, "=== 弹窗修复：flutter pub get ${java.time.LocalDateTime.now()} ===")
      val result = runInstall(installCommandFlutter(project), project)
      result.second.lineSequence().forEach { onLine(it) }
      val verified = result.first && !project.missingDependencies()
      writeLog(project, result.second)
      writeLog(project, "=== 弹窗修复 ${if (verified) "成功" else "失败 exit=${result.third}"} ===")
      return verified
    } finally {
      installing.set(false)
    }
  }

  private data class InstallCommand(val executable: String, val args: List<String>)

  private fun installCommandFlutter(project: CrossPlatformProject) =
      InstallCommand(
          File(FlutterMirror.sdkRoot(), "bin/flutter").absolutePath, listOf("pub", "get"))

  /** FUSE 共享存储上的工程必须 --no-bin-links（见类 KDoc）；私有目录不加。 */
  private fun installCommandNpm(project: CrossPlatformProject): InstallCommand {
    val args =
        mutableListOf(
            "install", "--no-audit", "--no-fund", "--registry=https://registry.npmmirror.com")
    if (inSharedStorage(project)) args.add("--no-bin-links")
    return InstallCommand(File(Environment.PREFIX, "bin/npm").absolutePath, args)
  }

  private fun inSharedStorage(project: CrossPlatformProject): Boolean =
      !project.root.canonicalFile.toPath()
          .startsWith(Environment.HOME.canonicalFile.toPath())

  // ---- 执行（m2：杀整棵进程树；m3：TMPDIR/PREFIX 补齐）----

  /** @return (退出码==0, 完整输出, 退出码描述) */
  private suspend fun runInstall(
      cmd: InstallCommand,
      project: CrossPlatformProject,
  ): Triple<Boolean, String, String> =
      withContext(Dispatchers.IO) {
        val appContext = com.tom.rv2ide.app.BaseApplication.getBaseInstance()
        if (appContext != null) {
          val commandLine =
              (listOf(cmd.executable) + cmd.args).joinToString(" ") { value ->
                "'" + value.replace("'", "'\\''") + "'"
              }
          val ubuntu =
              TaskShellRunner.runInUbuntuIfSelected(
                  appContext,
                  project.root,
                  commandLine,
                  INSTALL_TIMEOUT_MS,
              )
          if (ubuntu != null) {
            return@withContext Triple(
                ubuntu.success,
                ubuntu.output,
                if (ubuntu.success) "" else (ubuntu.failure ?: "exit=${ubuntu.exitCode}"))
          }
        }
        var proc: Process? = null
        try {
          proc =
              ProcessBuilder(listOf(cmd.executable) + cmd.args)
                  .apply {
                    directory(project.root)
                    val env = environment()
                    env["HOME"] = Environment.HOME.absolutePath
                    env["PREFIX"] = Environment.PREFIX.absolutePath
                    // TMPDIR 必须显式注入：App uid 无权建 /data/local/tmp，flutter/npm
                    // 的临时目录必失败（黑鲨实测 errno=13）。用户终端由 Termux 注入。
                    env["TMPDIR"] = Environment.TMP_DIR.absolutePath
                    env["PUB_CACHE"] = File(Environment.HOME, ".pub-cache").absolutePath
                    env["npm_config_cache"] = File(Environment.HOME, ".npm").absolutePath
                    env["PATH"] =
                        "${File(FlutterMirror.sdkRoot(), "bin").absolutePath}:" +
                            "${Environment.PREFIX}/bin:" +
                            (env["PATH"] ?: "")
                  }
                  .redirectErrorStream(true)
                  .start()
          val output = StringBuilder()
          val reader = Thread {
            try {
              proc.inputStream.bufferedReader().forEachLine { line ->
                synchronized(output) { output.appendLine(line) }
              }
            } catch (_: Exception) {}
          }
          reader.isDaemon = true
          reader.start()
          val finished = proc.waitFor(INSTALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
          if (!finished) {
            return@withContext Triple(false, output.toString(), "超时（10 分钟）")
          }
          reader.join(2_000) // 等 reader 收尾，尾部输出才完整
          val exit = proc.exitValue()
          Triple(exit == 0, output.toString(), if (exit == 0) "" else "exit=$exit")
        } catch (e: Exception) {
          log.warn("自动依赖安装异常", e)
          Triple(false, "", e.message ?: "异常")
        } finally {
          // 退出/超时清理：杀直接子进程。npm 起的 node 孙进程在超时分支后
          // 大概率已退出；真留孤儿也只是多占内存，下次安装幂等覆盖，可接受
          // （Process.descendants() 是 JDK 9+ API，Android 的 java.lang.Process
          // 没有它，无法整树杀——这是平台限制，不引入 Runtime.exec pkill 的
          // 复杂度）。
          runCatching { proc?.destroyForcibly() }
        }
      }

  // ---- 日志与提示（M2：完整输出落盘，闪条只带摘要+路径）----

  private fun logFile(project: CrossPlatformProject): File =
      File(File(project.root, ".acs"), "dependency-install.log").apply {
          parentFile?.mkdirs()
      }

  private fun writeLog(project: CrossPlatformProject, text: String) {
    runCatching { logFile(project).appendText(text + "\n") }
        .onFailure { log.debug("依赖安装日志写入失败", it) }
  }

  private suspend fun notifyProgress(project: CrossPlatformProject, label: String) {
    withContext(Dispatchers.Main) {
      flash("正在为 $label 工程安装依赖（${project.root.name}），完成后自动同步…")
    }
  }

  private fun notify(
      project: CrossPlatformProject,
      @Suppress("UNUSED_PARAMETER") success: Boolean,
      summary: String,
  ) {
    writeLog(project, summary)
    CoroutineScope(Dispatchers.Main).launch { flash(summary) }
  }

  /** flash* 必须主线程调（Flashbar.construct 要 inflate，IO 线程直调崩进程——实测）。 */
  private fun flash(message: String) {
    runCatching {
      when {
        message.contains("失败") || message.contains("未就绪") || message.contains("未安装") -> flashError(message)
        message.startsWith("正在") -> flashInfo(message)
        else -> flashSuccess(message)
      }
    }
        .onFailure { log.debug("闪条显示失败（无前台 Activity？）：{}", it.message) }
  }
}
