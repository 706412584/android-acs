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
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.templates.android

import android.content.Context
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.templates.AtcInterface
import com.tom.rv2ide.templates.preferences.Options
import java.io.File

/*
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 */

interface Template {
  val displayName: String

  /**
   * 模板的一句话中文描述，显示在向导卡片标题下方，帮助用户理解该模板适合做什么。
   * 空串表示不显示描述行（旧模板未配时保持原样）。
   */
  val description: String
    get() = ""

  /**
   * 是否是跨平台模板（一份代码出多个平台的产物）。
   *
   * <p>用于在向导里把这类模板**排到最前**并在卡片上打「跨平台」角标——它们是本 IDE
   * 相对其它 Android 工具链的差异化能力，值得优先被用户看到。当前为 true 的：
   * Compose Multiplatform / React Native / Flutter。
   *
   * <p>注意：跨平台指的是**产物/代码**跨平台，不是「这个模板生成的项目能在别的平台跑」
   * ——三个模板的编辑与构建入口都在 ACS 里，桌面与网页产物由 GitHub Actions 云端出。
   */
  val isCrossPlatform: Boolean
    get() = false

  /**
   * 模板 id：create_project 工具与模板目录用的稳定标识。
   *
   * <p>默认取实现类 simpleName（如 "EmptyActivity"、"McuEsp32Template"）——它与
   * {@link AtcWizardDialog} 现有的模板判定逻辑（按 simpleName 匹配）同一套名字，
   * 不引入第二套命名。需要别名时再覆写。
   */
  val templateId: String
    get() = this.javaClass.simpleName

  /**
   * 模板大类（AI 创建项目工具用）：
   * "android"（Gradle Android 工程）/ "firmware"（单片机纯 C 工程）/ "other"。
   *
   * <p>firmware 模板不生成 Gradle 工程：不需要 package_name，语言字段不适用。
   */
  val templateKind: String
    get() = "android"

  /** 模板支持的源码语言（"kotlin" / "java"）。空列表表示语言不适用（固件）。 */
  val supportedLanguages: List<String>
    get() = listOf("kotlin", "java")

  /**
   * 构建脚本方言是否由模板固定：true = 只生成 Gradle Kotlin DSL（.kts），false = 只生成
   * Groovy（build.gradle），null = 跟随用户选择（[Options.OPT_USE_GRADLE_KTS]）。
   *
   * <p>Flutter / Compose Multiplatform / Ubuntu 服务模板固定 Kotlin DSL，React Native
   * 固定 Groovy（与各自官方模板一致）；向导的 KTS 开关据此锁定，避免「选了 Groovy 却生成 .kts」。
   */
  val forcedUseGradleKts: Boolean?
    get() = null

  /** 是否需要 package_name（android 模板 true，固件模板 false）。 */
  val needsPackageName: Boolean
    get() = templateKind != "firmware"

  /** 是否需要 NDK（原生 C++ 模板）。 */
  val needsNdk: Boolean
    get() = false

  /** 是否强制保存在 ACS 主目录（GameActivity 的既有约束）。 */
  val requiresAcsHomeProjectsDir: Boolean
    get() = false

  val templateType: TemplateType

  /**
   * Configure global options when this template is selected. Override in specific templates to set
   * custom options.
   */
  fun configureOptions() {
    // Default: reset ALL options to defaults
    Options.resetToDefaults()
  }

  suspend fun create(
      context: Context,
      listener: AtcInterface.TemplateCreationListener?,
      options: TemplateOptions,
  )

  enum class TemplateType {
    ACTIVITY,
    FRAGMENT,
    COMPOSE,
    OTHER,
  }
}

data class TemplateOptions(
    val projectName: String,
    val packageId: String,
    val languageType: LanguageType,
    val minSdk: Int,
    val useKts: Boolean,
    val saveLocation: File,
    val appDisplayName: String = projectName,
    // 原生模板：已校验的项目级 CMake 版本；null 表示 ndk-build。
    val cmakeVersion: String? = null,
)
