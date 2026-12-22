/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.artificial.agent.tool

import android.content.Context
import com.tom.androidcodestudio.project.manager.PackageHelper
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.ai.tool.ProjectCreationPort
import com.tom.rv2ide.templates.TemplateNames
import com.tom.rv2ide.templates.TemplateProjectCreator
import com.tom.rv2ide.templates.android.Template
import com.tom.rv2ide.templates.android.TemplateRegistry
import com.tom.rv2ide.templates.android.etc.NativeCpp.Check
import com.tom.rv2ide.templates.preferences.Options
import com.tom.rv2ide.templates.preferences.WizardPreferences
import com.tom.rv2ide.utils.Environment
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * [ProjectCreationPort] 的 app 层实现：把工具层的创建请求接到模板系统
 * （[TemplateRegistry] + [TemplateProjectCreator]，与创建项目向导同一条链路）。
 *
 * <p><b>目录安全</b>：parent_dir 只接受两个项目根（默认项目目录 / ACS 主目录）或其
 * 子目录。模型不能把项目建到任意路径——向导里用户经 SAF 选目录是有确认弹窗的，
 * AI 路径没有人在看，必须白名单。
 *
 * <p><b>创建串行</b>：Options 互斥在 [TemplateProjectCreator]（进程级 Mutex，向导与
 * 本端口共用），本类不再持锁；Options 在创建后由快照恢复。
 */
class TemplateProjectCreationPort(private val context: Context) : ProjectCreationPort {

  override fun listTemplates(): List<ProjectCreationPort.TemplateInfo> =
      TemplateRegistry.getAllTemplates().map { it.toInfo() }

  override fun resolveParentDir(parentDir: String): File {
    val allowedRoots =
        listOfNotNull(
            canonicalOrNull(Environment.PROJECTS_DIR),
            canonicalOrNull(Environment.AT_ACSHOME_PROJECTS),
        )

    fun resolve(candidate: File): File? {
      // 规范化后落在任一允许根之下才放行。
      val canonical = canonicalOrNull(candidate) ?: return null
      val ok =
          allowedRoots.any { root ->
            canonical == root || canonical.startsWith(root.absolutePath + File.separator)
          }
      if (!ok || !canonical.isDirectory) return null
      return canonical
    }

    if (parentDir.isNotBlank()) {
      // 模型显式指定的目录：不白名单就报错（防止建到任意路径）。
      val candidate = File(parentDir)
      if (!candidate.isAbsolute) {
        throw ProjectCreationPort.ProjectCreationException(
            "parent_dir 必须是绝对路径：$parentDir")
      }
      return resolve(candidate)
          ?: run {
            val canonical = canonicalOrNull(candidate) ?: candidate
            throw ProjectCreationPort.ProjectCreationException(
                "parent_dir 不在允许的项目目录内或不是目录（可用根：${
                  allowedRoots.joinToString("、")}）：${canonical.absolutePath}")
          }
    }

    // 默认链：上次保存位置 → 默认项目目录。前者来自旧版迁移的偏好时可能指向
    // 旧包私有路径（/data/data/com.tom.rv2ide/...，新包不可访问）——那种目录
    // 对本 App 永远无效，静默回退默认目录而不是让创建失败。
    val lastSaved = WizardPreferences.getLastSaveLocation(context)?.takeIf { it.isNotBlank() }
    if (lastSaved != null) {
      resolve(File(lastSaved))?.let { return it }
    }
    val default = resolve(Environment.PROJECTS_DIR)
    checkNotNull(default) { "默认项目目录不可用" }
    return default
  }

  override fun create(request: ProjectCreationPort.Request): ProjectCreationPort.Result {
    val template =
        TemplateRegistry.getTemplateById(request.templateId)
            ?: throw ProjectCreationPort.ProjectCreationException(
                "模板不存在：${request.templateId}。请先 list_project_templates 获取可用 id。")

    // ---- 前置校验（向导同款规则；AI 路径此前绕过了它们，见审查 C2/m1）----
    // 项目名会同时成为目录名与 settings.gradle 的 rootProject.name——
    // isValidDirectoryName 只放行字母/数字/下划线，天然挡掉引号/反斜杠/换行/$ 等
    // 可跳出 Gradle 字符串字面量的注入载荷。
    if (!TemplateNames.isValidDirectoryName(request.projectName)) {
      throw ProjectCreationPort.ProjectCreationException(
          "项目名不符合规则（仅字母/数字/下划线，首字符为字母，≤255 字节）：" +
              request.projectName)
    }
    val displayName = request.displayName ?: request.projectName
    if (!TemplateNames.isValidDisplayName(displayName)) {
      throw ProjectCreationPort.ProjectCreationException("应用显示名包含非法字符。")
    }
    if (request.packageName.isNotEmpty() &&
        !PackageHelper.isValidPackageId(request.packageName)) {
      throw ProjectCreationPort.ProjectCreationException(
          "包名格式无效：${request.packageName}（形如 com.example.myapp）。请与用户确认。")
    }
    // minSdk 必须不高于模板的 compileSdk，否则生成即无法同步。
    if (request.minSdk > Options.OPT_COMPILE_SDK) {
      throw ProjectCreationPort.ProjectCreationException(
          "min_sdk(${request.minSdk}) 不能高于 compileSdk(${Options.OPT_COMPILE_SDK})。")
    }

    // 已存在的**非空**目录直接拒绝（模板可能覆盖/混入既有文件，失败清理还会
    // 误删它——见审查 M4）。空目录放行：可能是上次失败清理的残留空壳，TemplateProjectCreator
    // 的同语义检查会用掉它（两边判定必须一致，否则 AI 路径先拦、向导路径放行会分叉）。
    val projectDir = File(request.parentDir, request.projectName)
    if (projectDir.exists() &&
        (!projectDir.isDirectory || projectDir.listFiles()?.isNotEmpty() == true)) {
      throw ProjectCreationPort.ProjectCreationException(
          "目录已存在且非空：${projectDir.absolutePath}。请换一个项目名或目录。")
    }

    val language = resolveLanguage(template, request.language)
    if (request.language != null && template.supportedLanguages.isNotEmpty() &&
        request.language !in template.supportedLanguages) {
      throw ProjectCreationPort.ProjectCreationException(
          "模板 ${template.displayName} 只支持语言 ${template.supportedLanguages.joinToString("、")}，" +
              "不支持 ${request.language}。请改用受支持的语言或换模板。")
    }
    // 模板固定构建脚本方言时忽略请求里的 use_kts（并在有效值上传给模板与 Options）。
    val effectiveUseKts = template.forcedUseGradleKts ?: request.useKts

    // GameActivity 的 ACS 主目录约束：用模板元数据判断，不读全局 Options
    // （configureOptions 之后 flag 才置位，读旧值既会漏拦也会误拦——审查 M2）。
    if (template.requiresAcsHomeProjectsDir &&
        request.parentDir.absolutePath !=
            Environment.AT_ACSHOME_PROJECTS.absolutePath) {
      throw ProjectCreationPort.ProjectCreationException(
          "Game Activity 模板必须保存在 ACS 主目录" +
              "（${Environment.AT_ACSHOME_PROJECTS}）。请改用该目录后重试。")
    }

    val latch = CountDownLatch(1)
    val outcome = AtomicReference<Any?> (null) // Result | ProjectCreationException

    // Options 快照：AI 创建改完全局 Options 后恢复原状，否则会改变用户下次向导的
    // 默认值（use_kts/minSdk 残留——审查 m11）。快照与恢复都在创建服务的
    // 进程级互斥区内执行（见 TemplateProjectCreator 的「创建串行」）。
    val snapshot = Options.snapshot()
    val applyOptions: suspend () -> Unit = {
      // 模板配置走与向导一致的路径：configureOptions 清位 + 按请求覆盖。
      template.configureOptions()
      Options.OPT_USE_GRADLE_KTS = effectiveUseKts
      if (request.minSdk in 21..37) {
        Options.OPT_MIN_SDK = request.minSdk
      }
      if (!request.ndkVersion.isNullOrBlank()) {
        Options.OPT_SELECTED_NDK_VERSION = request.ndkVersion
      }
      if (!request.cmakeVersion.isNullOrBlank()) {
        // 向导路径有 resolveRunnableCMakeVersion 把关，AI 路径此前原样透传——
        // 模型按训练数据习惯传 3.22.1 之类，而官方仓库的 cmake 只有 x86-64 Linux 包，
        // arm64 设备上 AGP 自动下载后 exec 直接挂。必须在写进用户工程前拦下。
        // 试跑在 IO 线程：applyOptions 在创建服务的 Main 协程里执行（审查 R2），
        // validateCMakeVersion 的 ProcessBuilder.waitFor 与失败时的逐版本探测
        // 都是秒级阻塞，直接跑会把主线程卡出 ANR。
        val runnableCmake =
            withContext(Dispatchers.IO) { Check.resolveRunnableCMakeVersion(request.cmakeVersion) }
        if (runnableCmake == null) {
          val fallback =
              withContext(Dispatchers.IO) { Check.resolveRunnableCMakeVersion(null) }
                  ?.let { "当前可运行：$it。" }
                  ?: ""
          throw ProjectCreationPort.ProjectCreationException(
              "CMake ${request.cmakeVersion} 无法在本设备运行" +
                  "（未安装或架构不匹配；官方 sdkmanager 的 cmake 只有 x86-64，" +
                  "arm64 设备需用 IDE 提供的镜像版本）。$fallback" +
                  "请向用户确认改用可运行版本或留空改用 ndk-build。")
        }
        Options.OPT_CMAKE_VERSION = runnableCmake
      }
    }
    val restoreOptions: suspend () -> Unit = { Options.restore(snapshot) }

    // 模板创建是挂起函数（回调驱动），工具线程不能挂起——用 latch 同步等待。
    // 超时上限 10 分钟：模板生成本体很快（秒级），Gradle 镜像探测在网络差时可能拖分钟级。
    try {
      TemplateProjectCreator.create(
          context,
          TemplateProjectCreator.Request(
              template = template,
              projectName = request.projectName,
              packageName = request.packageName,
              displayName = displayName,
              // 语言不适用的模板（固件）传占位：create 链不消费它，但 data class
              // 字段非空；真实语言经 languageName() 报告（null → ""）。
              language = language ?: LanguageType.KOTLIN,
              minSdk = request.minSdk,
              useKts = effectiveUseKts,
              saveLocation = request.parentDir,
              cmakeVersion = request.cmakeVersion,
              applyOptions = applyOptions,
              restoreOptions = restoreOptions,
          ),
      ) { success, message, projectDir ->
        if (success && projectDir != null) {
          outcome.set(
              ProjectCreationPort.Result(
                  projectDir,
                  request.templateId,
                  languageName(language),
                  emptyList()))
        } else {
          outcome.set(
              ProjectCreationPort.ProjectCreationException(
                  message.ifBlank { "模板创建失败（无详细信息）" }))
        }
        latch.countDown()
      }
    } catch (e: Exception) {
      outcome.set(
          ProjectCreationPort.ProjectCreationException(
              "创建失败：${e.message ?: e.javaClass.simpleName}", e))
      latch.countDown()
    }

    // 轮询等待而非一次 await 满额（审查 M5）：用户点「停止」后取消信号要立刻生效，
    // 不能让本轮 agent 循环干等到 600s 超时。取消时创建仍在后台跑——如实告知，
    // 让模型引导用户稍后从主页检查，不要重复创建撞「目录已存在」。
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CREATE_TIMEOUT_SECONDS)
    while (outcome.get() == null) {
      if (System.nanoTime() >= deadline) {
        throw ProjectCreationPort.ProjectCreationException(
            "创建超时（>${CREATE_TIMEOUT_SECONDS}s）。项目可能仍在后台生成，请勿重复创建；" +
                "请告知用户稍后从主页检查该项目目录。")
      }
      if (!latch.await(200, TimeUnit.MILLISECONDS)) {
        continue
      }
      break
    }
    val result = outcome.get()
    if (result is ProjectCreationPort.Result) {
      return result
    }
    throw (result as? ProjectCreationPort.ProjectCreationException)
        ?: ProjectCreationPort.ProjectCreationException("创建失败（未知结果）")
  }

  private fun resolveLanguage(
      template: Template,
      requested: String?,
  ): LanguageType? {
    // 固件等非 Android 模板语言不适用：LanguageType 只有 JAVA/KOTLIN，
    // 硬选一个会在结果里谎报（实测固件结果报了 "language":"kotlin"）。
    if (template.supportedLanguages.isEmpty()) {
      return null
    }
    val base =
        when (requested?.lowercase()) {
          "java" -> LanguageType.JAVA
          else -> LanguageType.KOTLIN
        }
    // 与向导同一套强制规则（Compose/RN/Flutter → Kotlin，QuickDevelop → Java）。
    return TemplateProjectCreator.resolveLanguage(template, base)
  }

  private fun languageName(language: LanguageType?): String =
      when (language) {
        null -> "" // 语言不适用（固件模板）
        LanguageType.JAVA -> "java"
        else -> "kotlin"
      }

  private fun canonicalOrNull(file: File): File? =
      try {
        file.canonicalFile
      } catch (e: Exception) {
        null
      }

  // Java 构造器不支持命名参数，字段顺序与 ProjectCreationPort.TemplateInfo 一一对应。
  private fun Template.toInfo(): ProjectCreationPort.TemplateInfo =
      ProjectCreationPort.TemplateInfo(
          templateId,
          displayName,
          description,
          templateKind,
          supportedLanguages,
          needsPackageName,
          needsNdk,
          isCrossPlatform,
          requiresAcsHomeProjectsDir,
          forcedUseGradleKts,
      )

  companion object {
    private const val CREATE_TIMEOUT_SECONDS = 600L
  }
}
