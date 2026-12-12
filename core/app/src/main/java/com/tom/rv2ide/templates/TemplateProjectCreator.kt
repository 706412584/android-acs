package com.tom.rv2ide.templates

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.preferences.internal.BuildPreferences
import com.tom.rv2ide.services.builder.SlimBuildFiles
import com.tom.rv2ide.templates.GradleMirror
import com.tom.rv2ide.templates.android.Template
import com.tom.rv2ide.templates.android.TemplateOptions
import com.tom.rv2ide.templates.preferences.Options
import com.tom.rv2ide.templates.preferences.WizardPreferences
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 模板项目创建服务：向导（AtcWizardDialog）与 AI 助手（create_project 工具）共用的
 * 同一条生成链路。
 *
 * <p><b>为什么抽出来</b>：此前这段流程长在向导里，AI 创建项目若另写一份，两处会各自
 * 漂移（模板语言强制规则、Gradle 镜像换源、精简打包配置——任何一处漂移都意味着
 * 「AI 建的项目和向导建的不一样」）。抽取后向导只负责 UI 输入与校验，生成本体归这里。
 *
 * <p><b>职责边界</b>：
 * <ul>
 *   <li>本类不管 Options 的 UI 联动（switch 监听、CMake/NDK 选择对话框）——调用方
 *       在调 [create] 前把 Options 设好；
 *   <li>失败清理：模板回调失败或抛异常时删除项目目录（模板只建一半的目录不留）；
 *   <li>收尾（精简打包配置 + Gradle 镜像换源）与向导原实现完全一致。
 * </ul>
 *
 * <p><b>创建串行（进程级）</b>：全局 [Options] 是单例可变状态，模板在协程里**异步**
 * 读取它（`template.create` 内部读 OPT_USE_GRADLE_KTS / OPT_MIN_SDK 等）。两个创建
 * 并发（向导 + AI、两个会话）会互相覆盖对方的模板配置——第二个的
 * `configureOptions()` 会把第一个还没消费完的配置换掉。因此这里用**进程级**
 * [Mutex] 把「Options 应用 + 整个模板生成」包进同一临界区，向导与 AI 工具天然都
 * 走这条（向导从 generateProject 调用本类）。
 */
object TemplateProjectCreator {

  private const val TAG = "TemplateProjectCreator"

  /** 进程级创建互斥：临界区覆盖 Options 读改与整个 template.create（见类 KDoc）。 */
  private val creationMutex = Mutex()

  /** 创建请求：向导输入与 AI 工具参数归一到同一形状。 */
  data class Request(
      val template: Template,
      val projectName: String,
      val packageName: String,
      val displayName: String,
      /** 调用方解析好的语言；create 内部仍会执行模板强制规则。 */
      val language: LanguageType,
      val minSdk: Int,
      val useKts: Boolean,
      val saveLocation: File,
      /** 原生模板的 CMake 版本；null = ndk-build。 */
      val cmakeVersion: String? = null,
      /** Options 的应用动作：向导/AI 各自的 configureOptions + 覆盖项。 */
      val applyOptions: (suspend () -> Unit)? = null,
      /** 创建完成后（含收尾）恢复 Options 的快照动作；与 applyOptions 成对。 */
      val restoreOptions: (suspend () -> Unit)? = null,
  )

  /** 模板语言强制规则：与向导历史行为逐字一致。 */
  fun resolveLanguage(template: Template, requested: LanguageType): LanguageType {
    return when {
      template.templateId.contains("Compose", ignoreCase = true) -> LanguageType.KOTLIN
      // React Native / Flutter 的 Android 壳源码（MainActivity 等）都是 Kotlin。
      template.templateId in setOf("ReactNative", "Flutter") -> LanguageType.KOTLIN
      // Quick Develop 的组件封装只生成 Java 源码。
      template.templateId == "QuickDevelop" -> LanguageType.JAVA
      else -> requested
    }
  }

  /**
   * 执行创建。
   *
   * <p><b>失败清理</b>：模板回调失败或抛异常时，删除本次创建的项目目录——
   * 模板可能已经写了半堆文件，留着等于半成品。**仅当目录是本次新建时才删**
   * （existedBefore 判定）：调用方前置校验（向导 validateInputs / 工具端口）是
   * TOCTOU 的，并发同名创建时失败方绝不能删掉另一方正在写的目录。
   *
   * @param onResult 结果回调（成功路径在主线程回调；失败路径在回调线程）：
   * success/message/projectDir 与 TemplateCreationListener 语义一致。
   */
  fun create(
      context: Context,
      request: Request,
      onResult: (success: Boolean, message: String, projectDir: File?) -> Unit,
  ) {
    val template = request.template
    val projectDir = File(request.saveLocation, request.projectName)

    // 已存在的**非空**目录一律拒绝（模板可能覆盖既有文件，失败清理也绝不能碰
    // 既有项目）。空目录放行：可能是向导旧流程/上次失败清理的残留空壳，直接用。
    // r02 发布实测：向导先 mkdirs 预建目录再调本方法，若「已存在一律拒绝」，
    // 向导 100% 撞上自己刚建的目录，所有项目创建都报「目录已存在」。
    if (projectDir.exists()) {
      if (!projectDir.isDirectory) {
        onResult(false, "目标路径被同名文件占用: $projectDir", null)
        return
      }
      val leftover = projectDir.listFiles()
      if (leftover != null && leftover.isNotEmpty()) {
        onResult(false, "目录已存在且非空: $projectDir", null)
        return
      }
    } else {
      val created =
          try {
            projectDir.mkdirs()
          } catch (_: SecurityException) {
            false
          }
      if (!created || !projectDir.isDirectory) {
        onResult(false, "无法创建目录: $projectDir", null)
        return
      }
    }

    WizardPreferences.setLastSaveLocation(context, request.saveLocation.absolutePath)
    WizardPreferences.addRecentProject(context, projectDir.absolutePath)

    val language = resolveLanguage(template, request.language)

    // AssetManager 要在这里取好：AI 路径没有对话框生命周期，模板回调到达时
    // 原始 context 可能已不可用（向导场景实测：对话框 dismiss 后 fragment 脱离）。
    val assets = context.assets

    CoroutineScope(Dispatchers.Main).launch {
      // 整个模板生成（含异步回调消费全局 Options 的窗口）都在互斥区内：
      // 见类 KDoc「创建串行」。
      creationMutex.withLock {
        try {
          request.applyOptions?.invoke()
          template.create(
              context,
              object : AtcInterface.TemplateCreationListener {
                override fun onTemplateSelected(templateName: String) {}

                override fun onCreationCancelled() {
                  onResult(false, "创建已取消", null)
                }

                override fun onTemplateCreated(success: Boolean, message: String) {
                  onResult(success, message, if (success) projectDir else null)
                }

                override fun onTemplateCreated(
                    success: Boolean,
                    message: String,
                    createdDir: File?,
                ) {
                  val dir = createdDir ?: projectDir
                  if (!success) {
                    // 半成品不留：失败时清掉本次新建的目录（见 KDoc 的
                    // existedBefore 约定——这里目录必为本次新建，mkdirs 刚建）。
                    deleteQuietly(projectDir)
                    onResult(false, message, null)
                    return
                  }
                  // 先完成 wrapper 换源再回调成功，避免初始化抢在改写前使用原地址。
                  CoroutineScope(Dispatchers.IO).launch {
                    exportSlimConfig(template, dir, assets)
                    applyGradleMirror(dir)
                    // 跨平台工程依赖「无感」安装（pub get / npm install）：IDE 同步
                    // 依赖 node_modules/.dart_tool，缺依赖时首次打开必报「项目初始化
                    // 失败」（RN 的 settings.gradle includeBuild 阶段就挂）。
                    // 与创建流程并行、不阻塞 onResult——安装有自己的进度/失败闪条
                    // （失败可见原因，工程照常打开）。
                    if (template.isCrossPlatform) {
                      com.tom.rv2ide.services.builder.CrossPlatformDependencyInstaller
                          .installAfterCreation(dir)
                    }
                    withContext(Dispatchers.Main) { onResult(true, message, dir) }
                  }
                }
              },
              TemplateOptions(
                  request.projectName,
                  request.packageName,
                  language,
                  request.minSdk,
                  request.useKts,
                  request.saveLocation,
                  request.displayName,
                  cmakeVersion = request.cmakeVersion,
              ),
          )
        } catch (e: Exception) {
          deleteQuietly(projectDir)
          onResult(false, "Error: ${e.message}", null)
        } finally {
          // 全局 Options 是进程级单例：AI 创建改写后必须恢复，否则污染用户
          // 下次向导的默认值。放在互斥区内保证与 applyOptions 同临界区。
          request.restoreOptions?.invoke()
        }
      }
    }
  }

  /**
   * 按设置为原生 Android 模板导出精简打包配置。失败只记日志：工程已经建好，
   * 不该因为一个可选配置把创建判成失败。
   */
  private fun exportSlimConfig(template: Template, projectDir: File, assets: AssetManager) {
    if (!BuildPreferences.slimTemplateExport || template.isCrossPlatform) {
      return
    }
    try {
      com.tom.rv2ide.templates.SlimTemplateExport.write(projectDir) { name ->
        assets.open("${SlimBuildFiles.ASSET_DIR}/$name")
      }
      Log.i(TAG, "已为 ${projectDir.name} 导出精简打包配置")
    } catch (e: Exception) {
      Log.w(TAG, "导出精简打包配置失败：${projectDir.name}", e)
    }
  }

  /**
   * 后台换源（原向导 applyGradleMirror 的搬移）：探测或改写失败不判失败，
   * 保持模板原有 distributionUrl。
   */
  private suspend fun applyGradleMirror(projectDir: File) {
    try {
      // 用户显式选的优先；没选过用默认（国内镜像）。
      // 注意默认值不是硬编码限制——pickReachable 会预检并依次试其它候选。
      val preferred =
          BuildPreferences.gradleMirrorId.takeIf { it.isNotBlank() }
              ?: GradleMirror.defaultMirrorId()
      // 从工程当前 wrapper 里读出 Gradle 版本，据此探测（不同版本可用性可能不同）。
      val version =
          GradleMirror.readGradleVersion(projectDir)
              ?: run {
                Log.d(TAG, "工程里读不到 Gradle 版本，跳过镜像改写：${projectDir.name}")
                return
              }
      val mirror =
          GradleMirror.pickReachable(version, preferred)
              ?: run {
                Log.w(TAG, "所有 Gradle 镜像都不可达，保持模板原有 distributionUrl")
                return
              }
      GradleMirror.rewriteWrapper(projectDir, mirror)
      Log.i(TAG, "已为 ${projectDir.name} 选用 Gradle 镜像：${mirror.label}")
    } catch (e: Exception) {
      Log.w(TAG, "Gradle 镜像换源失败：${projectDir.name}", e)
    }
  }

  private fun deleteQuietly(dir: File) {
    try {
      dir.deleteRecursively()
    } catch (e: Exception) {
      Log.w(TAG, "清理半成品目录失败: ${dir.absolutePath}", e)
    }
  }
}
