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

package com.tom.rv2ide.templates.android

import android.content.Context
import android.util.Log
import com.tom.androidcodestudio.project.manager.PackageHelper
import com.tom.androidcodestudio.project.manager.ProjectManager
import com.tom.androidcodestudio.project.manager.SdkVersionHelper
import com.tom.androidcodestudio.project.manager.builder.ProjectStructBuilder
import com.tom.androidcodestudio.project.manager.builder.ProjectType
import com.tom.androidcodestudio.project.manager.builder.module.ProguardRulesPresets
import com.tom.androidcodestudio.project.manager.builder.module.ProguardRulesWriter
import com.tom.androidcodestudio.project.manager.builder.toplevel.*
import com.tom.rv2ide.templates.*
import com.tom.rv2ide.templates.preferences.Options
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ubuntu 服务 App（PHP Web）模板：生成一个不依赖 ACS 的独立 Android 工程。
 *
 * <p>生成的工程自带两份本地模块（`:proot` 与 `:ubuntuservice`）、按 ABI 划分的 rootfs
 * assets，以及一个可启动前台 Ubuntu 服务的 [MainActivity]。编译出的 APK 离线解压 rootfs，
 * 用 proot 启动默认 PHP 内置服务器并通过 WebView 预览；应用内还能按需下载安装其他组件
 * （Nginx、Python、Node.js、Redis、数据库等）或自定义 apt 包。
 */
class UbuntuServiceTemplate : Template {
  override val displayName = UbuntuServiceTemplateSources.TEMPLATE_DISPLAY_NAME

  override val description = UbuntuServiceTemplateSources.TEMPLATE_DESCRIPTION

  override val supportedLanguages = listOf("kotlin")
  override val forcedUseGradleKts = true
  override val templateKind = "android"
  override val templateType = Template.TemplateType.OTHER

  override fun configureOptions() {
    Options.resetToDefaults()
    // 本模板的生成器只输出 Kotlin DSL 构建脚本。
    Options.OPT_USE_GRADLE_KTS = true
  }

  private val projectStructBuilder = ProjectStructBuilder()
  private val topLevelGradleWriter = TopLevelGradleWriter()
  private val settingsGradleWriter = SettingsGradleWriter()
  private val versionCatalogWriter = VersionCatalogWriter()
  private val gradlePropertiesWriter = GradlePropertiesWriter()
  private val proguardRulesWriter = ProguardRulesWriter()

  private val assetsBase = UbuntuServiceTemplateSources.TEMPLATE_ASSET_ROOT

  // 复用 EmptyActivity 的 Gradle wrapper 与资源（主题/图标/配色），避免重复维护同一套资产。
  private val wrapperAssetBase = "EmptyActivity/gradle"
  private val resourcesAssetBase = "EmptyActivity/resources"

  override suspend fun create(
      context: Context,
      listener: AtcInterface.TemplateCreationListener?,
      options: TemplateOptions,
  ) = withContext(Dispatchers.IO) {
    try {
      Log.d(TAG, "create() started for ${options.projectName}")
      val effectiveMinSdk = maxOf(options.minSdk, 26)

      val packageHelper =
          PackageHelper.createForProject(context, options.projectName.lowercase() + "_project")
      packageHelper.setPackageIdBlocking(options.packageId)
      val packageId = packageHelper.getPackageId()

      SdkVersionHelper.getInstance(context)
          .setAllSdkVersionsBlocking(effectiveMinSdk, TARGET_SDK, TARGET_SDK)

      val projectRoot = File(options.saveLocation, options.projectName)
      projectRoot.mkdirs()

      val structResult =
          projectStructBuilder.buildProjectStructure(
              moduleName = "app",
              projectType = ProjectType.KOTLIN,
              packageId = packageId,
              baseDir = projectRoot,
              hasLayout = false,
          )
      if (!structResult.success) {
        throw IllegalStateException("创建工程结构失败：${structResult.message}")
      }

      copyWrapperFiles(context, projectRoot)
      copyResourceFiles(context, projectRoot)

      writeGradleFiles(projectRoot, packageId, effectiveMinSdk)
      writeRuntimeModules(context, projectRoot)
      writeStaticAssets(context, projectRoot)
      writeAppSources(projectRoot, packageId, options.appDisplayName)

      // 最后一步：下载/校验并复制 runtime 包。失败抛出，由 TemplateProjectCreator 清理半成品。
      UbuntuServiceRuntimePacks.copyPacksIntoProject(context, projectRoot) { line ->
        Log.d(TAG, "[runtime] $line")
      }

      val projectManager = ProjectManager.getInstance(context)
      val projectInfo =
          projectManager.createTemplateProjectInfo(
              projectName = options.projectName,
              projectDir = projectRoot.absolutePath,
              projectType = "Ubuntu Service",
          )
      projectManager.addProjectBlocking(projectInfo)

      Log.d(TAG, "Ubuntu Service project created at ${projectRoot.absolutePath}")
      withContext(Dispatchers.Main) {
        listener?.onTemplateCreated(
            true,
            "Ubuntu 服务 App 工程已创建：${projectRoot.absolutePath}",
            projectRoot,
        )
      }
    } catch (e: Exception) {
      Log.e(TAG, "Error creating Ubuntu service project", e)
      withContext(Dispatchers.Main) {
        listener?.onTemplateCreated(false, "创建 Ubuntu 服务 App 工程失败：${e.message}", null)
      }
    }
    Unit
  }

  private fun writeGradleFiles(
      projectRoot: File,
      packageId: String,
      effectiveMinSdk: Int,
  ) {
    val compileSdk = Options.OPT_COMPILE_SDK
    val compileSdkMinor = Options.OPT_COMPILE_SDK_MINOR

    val versions = buildList {
      add(catalogVersion { name("agp"); version(ANDROID_GRADLE_PLUGIN_VERSION) })
      add(catalogVersion { name("kotlin"); version(KOTLIN_VERSION) })
      add(catalogVersion { name("coreKtx"); version(ANDROIDX_CORE_KTEXT_VERSION) })
      add(catalogVersion { name("appcompat"); version(ANDROIDX_APPCOMPAT_VERSION) })
      add(catalogVersion { name("material"); version(GOOGLE_MATERIAL_COMPONENTS_VERSION) })
      add(catalogVersion { name("constraintlayout"); version(ANDROIDX_CONSTRAINTLAYOUT_VERSION) })
    }
    val plugins = buildList {
      add(catalogPlugin { alias("android-application"); id("com.android.application"); versionRef("agp") })
      add(catalogPlugin { alias("android-library"); id("com.android.library"); versionRef("agp") })
      add(catalogPlugin { alias("kotlin-android"); id("org.jetbrains.kotlin.android"); versionRef("kotlin") })
    }
    val libraries = buildList {
      add(
          catalogLibrary {
            alias("androidx-core-ktx")
            group("androidx.core")
            name("core-ktx")
            versionRef("coreKtx")
          })
      add(
          catalogLibrary {
            alias("androidx-appcompat")
            group("androidx.appcompat")
            name("appcompat")
            versionRef("appcompat")
          })
      add(
          catalogLibrary {
            alias("material")
            group("com.google.android.material")
            name("material")
            versionRef("material")
          })
      add(
          catalogLibrary {
            alias("androidx-constraintlayout")
            group("androidx.constraintlayout")
            name("constraintlayout")
            versionRef("constraintlayout")
          })
    }
    val gradleDir = File(projectRoot, "gradle").apply { mkdirs() }
    versionCatalogWriter.writeToFile(gradleDir, versions, plugins, libraries)

    val topLevelPlugins =
        listOf(
            com.tom.androidcodestudio.project.manager.builder.toplevel.GradlePlugin(
                id = "android.application", apply = false, useAlias = true),
            com.tom.androidcodestudio.project.manager.builder.toplevel.GradlePlugin(
                id = "android.library", apply = false, useAlias = true),
            com.tom.androidcodestudio.project.manager.builder.toplevel.GradlePlugin(
                id = "kotlin.android", apply = false, useAlias = true),
        )
    topLevelGradleWriter.writeToFile(projectRoot, GradleFileType.KTS, topLevelPlugins)

    val settingsConfig = settingsGradleConfig {
      pluginManagement(RepositoryPresets.STANDARD_KTS)
      dependencyResolution(RepositoryPresets.DEPENDENCY_RESOLUTION_KTS)
      rootProjectName(projectRoot.name)
      include(":app")
      include(":proot")
      include(":ubuntuservice")
    }
    settingsGradleWriter.writeToFile(projectRoot, SettingsGradleFileType.KTS, settingsConfig)

    gradlePropertiesWriter.writeToFile(projectRoot, GradlePropertiesPresets.STANDARD_ANDROID)

    val appDir = File(projectRoot, "app").apply { mkdirs() }
    File(appDir, "build.gradle.kts")
        .writeText(
            UbuntuServiceTemplateSources.appBuildGradleKts(
                UbuntuServiceTemplateSources.AppGradleParams(
                    packageId = packageId,
                    compileSdk = compileSdk,
                    compileSdkMinor = compileSdkMinor,
                    minSdk = effectiveMinSdk,
                    targetSdk = TARGET_SDK,
                    buildToolsVersion = Options.OPT_BUILD_TOOLS_VERSION,
                )
            )
        )
    proguardRulesWriter.writeToFile(appDir, ProguardRulesPresets.DEFAULT_ANDROID)
  }

  private fun writeRuntimeModules(context: Context, projectRoot: File) {
    val modulesAssetBase = "$assetsBase/modules"
    val prootSrcAsset = "$modulesAssetBase/proot"
    val ubuntuserviceSrcAsset = "$modulesAssetBase/ubuntuservice"

    copyAssetFolder(context, prootSrcAsset, File(projectRoot, "proot"))
    copyAssetFolder(context, ubuntuserviceSrcAsset, File(projectRoot, "ubuntuservice"))

    val prootDir = File(projectRoot, "proot")
    val ubuntuserviceDir = File(projectRoot, "ubuntuservice")
    requireFile(File(prootDir, "src/main/java"), "proot 源码")
    requireFile(File(prootDir, "src/main/jniLibs"), "proot jniLibs")
    requireFile(File(ubuntuserviceDir, "src/main/java"), "ubuntuservice 源码")

    ensureEmptyManifest(prootDir)
    ensureEmptyManifest(ubuntuserviceDir)

    val compileSdk = Options.OPT_COMPILE_SDK
    val compileSdkMinor = Options.OPT_COMPILE_SDK_MINOR
    File(prootDir, "build.gradle.kts")
        .writeText(
            UbuntuServiceTemplateSources.prootModuleBuildGradleKts(
                compileSdk = compileSdk,
                compileSdkMinor = compileSdkMinor,
                minSdk = 26,
            ))
    File(ubuntuserviceDir, "build.gradle.kts")
        .writeText(
            UbuntuServiceTemplateSources.ubuntuserviceModuleBuildGradleKts(
                compileSdk = compileSdk,
                compileSdkMinor = compileSdkMinor,
                minSdk = 26,
            ))

    // 许可证说明放到工程根，便于随 APK 分发时随工程可见。
    val noticeAsset = "$prootSrcAsset/NOTICE-proot.txt"
    val noticeDest = File(projectRoot, "NOTICE-proot.txt")
    copyAssetFile(context, noticeAsset, noticeDest)
    copyAssetFile(context, noticeAsset, File(projectRoot, "app/src/main/assets/NOTICE-proot.txt"))
  }

  private fun writeStaticAssets(context: Context, projectRoot: File) {
    val assetsDir = File(projectRoot, "app/src/main/assets").apply { mkdirs() }
    copyAssetFile(
        context,
        UbuntuServiceTemplateSources.SERVICE_PROPERTIES_ASSET,
        File(assetsDir, "service.properties"),
    )
    copyAssetFolder(
        context,
        "$assetsBase/site",
        File(assetsDir, "site"),
    )
    requireFile(File(assetsDir, "site/index.php"), "PHP 示例页面")
  }

  private fun writeAppSources(projectRoot: File, packageId: String, appDisplayName: String) {
    val appDir = File(projectRoot, "app")
    val sourceDir = File(appDir, "src/main/kotlin/${packageId.replace('.', '/')}").apply { mkdirs() }
    File(sourceDir, "MainActivity.kt")
        .writeText(
            UbuntuServiceTemplateSources.mainActivityKotlin(
                packageId = packageId,
                appDisplayName = appDisplayName,
                port = DEFAULT_PORT,
            ))

    File(appDir, "src/main/AndroidManifest.xml")
        .also { it.parentFile?.mkdirs() }
        .writeText(UbuntuServiceTemplateSources.manifestXml())

    val valuesDir = File(appDir, "src/main/res/values").apply { mkdirs() }
    File(valuesDir, "strings.xml").writeText(TemplateNames.appNameXml(appDisplayName))

    File(projectRoot, "README.md")
        .writeText(
            UbuntuServiceTemplateSources.readme(
                projectName = projectRoot.name,
                packageId = packageId,
                port = DEFAULT_PORT,
            ))
  }

  private fun ensureEmptyManifest(moduleDir: File) {
    val manifest = File(moduleDir, "src/main/AndroidManifest.xml")
    if (!manifest.isFile) {
      manifest.parentFile?.mkdirs()
      manifest.writeText("<manifest/>\n")
    }
  }

  private fun requireFile(file: File, label: String) {
    if (!file.exists()) throw IllegalStateException("缺少模板文件：$label (${file.absolutePath})")
  }

  private fun copyWrapperFiles(context: Context, projectRoot: File) {
    val destGradlew = File(projectRoot, "gradlew")
    copyAssetFile(context, "$wrapperAssetBase/gradlew", destGradlew)
    destGradlew.setExecutable(true, false)
    copyAssetFile(context, "$wrapperAssetBase/gradlew.bat", File(projectRoot, "gradlew.bat"))
    copyAssetFolder(context, "$wrapperAssetBase/wrapper", File(projectRoot, "gradle/wrapper"))
    requireFile(File(projectRoot, "gradle/wrapper/gradle-wrapper.properties"), "Gradle wrapper")
  }

  private fun copyResourceFiles(context: Context, projectRoot: File) {
    val resDir = File(projectRoot, "app/src/main/res")
    copyAssetFolder(context, resourcesAssetBase, resDir)
    requireFile(File(resDir, "values/themes.xml"), "模板主题资源")
  }

  private fun copyAssetFolder(context: Context, assetPath: String, destDir: File) {
    val children = context.assets.list(assetPath).orEmpty()
    if (children.isEmpty()) {
      copyAssetFile(context, assetPath, destDir)
      return
    }
    destDir.mkdirs()
    for (child in children) {
      copyAssetFolder(context, "$assetPath/$child", File(destDir, child))
    }
  }

  private fun copyAssetFile(context: Context, assetPath: String, destFile: File) {
    destFile.parentFile?.mkdirs()
    context.assets.open(assetPath).use { input ->
      destFile.outputStream().use { output -> input.copyTo(output) }
    }
  }

  companion object {
    private const val TAG = "UbuntuServiceTemplate"
    private const val DEFAULT_PORT = 8080
    private const val TARGET_SDK = 34
  }
}
