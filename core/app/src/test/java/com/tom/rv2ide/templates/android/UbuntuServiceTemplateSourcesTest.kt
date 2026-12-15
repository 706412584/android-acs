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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定 Ubuntu 服务 App 模板生成的关键构建配置、Manifest 与界面契约。 */
class UbuntuServiceTemplateSourcesTest {

  private val pkg = "com.example.ubuntusvc"

  private fun appParams(
      compileSdkMinor: Int? = null,
      buildToolsVersion: String? = null,
  ): UbuntuServiceTemplateSources.AppGradleParams =
      UbuntuServiceTemplateSources.AppGradleParams(
          packageId = pkg,
          compileSdk = 36,
          compileSdkMinor = compileSdkMinor,
          minSdk = 26,
          targetSdk = 34,
          versionCode = 1,
          versionName = "1.0",
          buildToolsVersion = buildToolsVersion,
      )

  @Test
  fun constantsMatchTemplateAssetLayout() {
    assertEquals("UbuntuServiceTemplate", UbuntuServiceTemplateSources.TEMPLATE_ASSET_ROOT)
    assertEquals("Ubuntu 服务 App（PHP Web）", UbuntuServiceTemplateSources.TEMPLATE_DISPLAY_NAME)
    assertTrue(UbuntuServiceTemplateSources.TEMPLATE_DESCRIPTION.contains("下载"))
    assertTrue(UbuntuServiceTemplateSources.TEMPLATE_DESCRIPTION.contains("组件"))
    assertTrue(UbuntuServiceTemplateSources.TEMPLATE_DESCRIPTION.contains("自定义"))
    assertEquals(
        "UbuntuServiceTemplate/site/index.php",
        UbuntuServiceTemplateSources.SITE_INDEX_ASSET,
    )
    assertEquals(
        "UbuntuServiceTemplate/service.properties",
        UbuntuServiceTemplateSources.SERVICE_PROPERTIES_ASSET,
    )
    assertEquals(34, UbuntuServiceTemplateSources.TARGET_SDK)
  }

  @Test
  fun appBuildGradleHasFlavorsPackagingAndTemplateDependencies() {
    val g = UbuntuServiceTemplateSources.appBuildGradleKts(appParams())

    assertTrue(g.contains("alias(libs.plugins.android.application)"))
    assertTrue(g.contains("alias(libs.plugins.kotlin.android)"))
    assertTrue(g.contains("namespace = \"$pkg\""))
    assertTrue(g.contains("compileSdk = 36"))
    assertTrue(g.contains("applicationId = \"$pkg\""))
    assertTrue(g.contains("minSdk = 26"))
    assertTrue(g.contains("targetSdk = 34"))
    assertTrue(g.contains("versionCode = 1"))
    assertTrue(g.contains("versionName = \"1.0\""))

    assertTrue(g.contains("flavorDimensions += \"abi\""))
    assertTrue(g.contains("create(\"arm64\")"))
    assertTrue(g.contains("create(\"v7a\")"))
    assertTrue(g.contains("dimension = \"abi\""))
    assertTrue(g.contains("abiFilters += \"arm64-v8a\""))
    assertTrue(g.contains("abiFilters += \"armeabi-v7a\""))

    assertTrue(g.contains("sourceCompatibility = JavaVersion.VERSION_17"))
    assertTrue(g.contains("targetCompatibility = JavaVersion.VERSION_17"))
    assertTrue(
        g.contains(
            "jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)",
        )
    )

    assertTrue(g.contains("useLegacyPackaging = true"))
    assertTrue(
        g.contains(
            "keepDebugSymbols += listOf(\"**/libproot.so\", \"**/libproot-loader.so\", " +
                "\"**/libproot-loader32.so\", \"**/libtalloc.so\", \"**/libandroid-shmem.so\")",
        )
    )
    assertTrue(g.contains("androidResources"))
    assertTrue(g.contains("noCompress += listOf(\"bin\")"))

    assertTrue(g.contains("implementation(project(\":ubuntuservice\"))"))
    assertTrue(g.contains("implementation(libs.androidx.core.ktx)"))
    assertTrue(g.contains("implementation(libs.androidx.appcompat)"))
    assertTrue(g.contains("implementation(libs.material)"))
    assertTrue(g.contains("implementation(libs.androidx.constraintlayout)"))
    assertFalse(g.contains("testInstrumentationRunner"))
  }

  @Test
  fun compileSdkMinorAndBuildToolsAreEmittedOnlyWhenPresent() {
    val full =
        UbuntuServiceTemplateSources.appBuildGradleKts(
            appParams(compileSdkMinor = 2, buildToolsVersion = "36.1.0")
        )
    assertTrue(full.contains("compileSdkMinor = 2"))
    assertTrue(full.contains("buildToolsVersion = \"36.1.0\""))

    val minimal = UbuntuServiceTemplateSources.appBuildGradleKts(appParams())
    assertFalse(minimal.contains("compileSdkMinor"))
    assertFalse(minimal.contains("buildToolsVersion"))
  }

  @Test
  fun prootModuleGradleIsSelfContainedLibrary() {
    val g = UbuntuServiceTemplateSources.prootModuleBuildGradleKts(36, 2, 26)

    assertTrue(g.contains("alias(libs.plugins.android.library)"))
    assertTrue(g.contains("alias(libs.plugins.kotlin.android)"))
    assertTrue(g.contains("namespace = \"com.tom.rv2ide.proot\""))
    assertTrue(g.contains("compileSdk = 36"))
    assertTrue(g.contains("compileSdkMinor = 2"))
    assertTrue(g.contains("minSdk = 26"))
    assertTrue(g.contains("implementation(\"org.apache.commons:commons-compress:1.21\")"))
    assertTrue(g.contains("implementation(\"androidx.annotation:annotation:1.7.1\")"))
    assertFalse("库模块不能有 applicationId", g.contains("applicationId"))
    assertFalse("不能依赖 ACS 的 BuildConfig", g.contains("BuildConfig"))
    assertFalse(g.contains("composite"))

    val noMinor = UbuntuServiceTemplateSources.prootModuleBuildGradleKts(36, null)
    assertFalse(noMinor.contains("compileSdkMinor"))
  }

  @Test
  fun ubuntuserviceModuleGradleDependsOnProot() {
    val g = UbuntuServiceTemplateSources.ubuntuserviceModuleBuildGradleKts(36, 2, 26)

    assertTrue(g.contains("namespace = \"com.tom.rv2ide.ubuntuservice\""))
    assertTrue(g.contains("compileSdk = 36"))
    assertTrue(g.contains("compileSdkMinor = 2"))
    assertTrue(g.contains("minSdk = 26"))
    assertTrue(g.contains("api(project(\":proot\"))"))
    assertFalse(g.contains("applicationId"))
    assertFalse(g.contains("BuildConfig"))

    val noMinor = UbuntuServiceTemplateSources.ubuntuserviceModuleBuildGradleKts(36, null)
    assertFalse(noMinor.contains("compileSdkMinor"))
  }

  @Test
  fun manifestDeclaresPermissionsForegroundServiceAndLauncher() {
    val m = UbuntuServiceTemplateSources.manifestXml()

    for (permission in
        listOf(
            "INTERNET",
            "FOREGROUND_SERVICE",
            "FOREGROUND_SERVICE_SPECIAL_USE",
            "POST_NOTIFICATIONS",
            "WAKE_LOCK",
        )) {
      assertTrue(
          "缺少权限 $permission",
          m.contains("android:name=\"android.permission.$permission\""),
      )
    }
    assertTrue(m.contains("android:usesCleartextTraffic=\"true\""))
    assertTrue(m.contains("android:allowBackup=\"true\""))
    assertTrue(m.contains("android:icon=\"@mipmap/ic_launcher\""))
    assertTrue(m.contains("android:label=\"@string/app_name\""))
    assertTrue(m.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
    assertTrue(m.contains("android:theme=\"@style/AppTheme\""))

    assertTrue(m.contains("android:name=\".MainActivity\""))
    assertTrue(m.contains("android:configChanges=\"orientation|screenSize|keyboardHidden|screenLayout|smallestScreenSize\""))
    assertTrue(m.contains("android.intent.action.MAIN"))
    assertTrue(m.contains("android.intent.category.LAUNCHER"))

    assertTrue(
        m.contains(
            "android:name=\"com.tom.rv2ide.ubuntuservice.UbuntuServerService\"",
        )
    )
    assertTrue(m.contains("android:exported=\"false\""))
    assertTrue(m.contains("android:foregroundServiceType=\"specialUse\""))
    assertTrue(m.contains("android:name=\"android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE\""))
    assertTrue(m.contains("android:value=\"local_ubuntu_service\""))
  }

  @Test
  fun mainActivityBindsServiceAndImplementsListenerContract() {
    val kt = UbuntuServiceTemplateSources.mainActivityKotlin(pkg, "我的 Ubuntu 服务", 8080)

    assertTrue(kt.startsWith("package $pkg"))
    assertTrue(kt.contains("import android.Manifest"))
    assertTrue(kt.contains("import android.content.*"))
    assertTrue(kt.contains("import android.content.pm.PackageManager"))
    assertTrue(kt.contains("import android.os.Build"))
    assertTrue(kt.contains("import android.os.Bundle"))
    assertTrue(kt.contains("import android.webkit.WebView"))
    assertTrue(kt.contains("import android.widget.*"))
    assertTrue(kt.contains("import androidx.appcompat.app.AppCompatActivity"))
    assertTrue(kt.contains("import com.tom.rv2ide.ubuntuservice.*"))

    assertTrue(kt.contains("class MainActivity : AppCompatActivity(), UbuntuServiceListener"))
    assertTrue(kt.contains("setContentView(root)"))
    assertTrue(kt.contains("WebView"))
    assertTrue(kt.contains("http://127.0.0.1:8080/"))
    assertTrue(kt.contains("我的 Ubuntu 服务"))

    assertTrue(
        kt.contains(
            "bindService(Intent(this, UbuntuServerService::class.java), connection, Context.BIND_AUTO_CREATE)",
        )
    )
    assertTrue(kt.contains("UbuntuServerService.LocalBinder"))
    assertTrue(kt.contains("addListener(this@MainActivity)"))
    assertTrue(kt.contains("removeListener(this@MainActivity)"))
    assertTrue(kt.contains("UbuntuServerService.requestStart(this@MainActivity)"))
    assertTrue(kt.contains("service?.requestStopFromClient()"))
    assertTrue(kt.contains("UbuntuServerService.requestStop(this@MainActivity)"))
    assertTrue(kt.contains("override fun onUbuntuServiceState(state: ServiceSupervisor.State, message: String?)"))
    assertTrue(kt.contains("override fun onUbuntuServiceLog(line: String)"))
    assertTrue(kt.contains("Manifest.permission.POST_NOTIFICATIONS"))
    assertTrue(kt.contains("PackageManager.PERMISSION_GRANTED"))
    assertTrue(kt.contains("Build.VERSION_CODES.TIRAMISU"))
    assertTrue(kt.contains("currentLog()"))
    assertTrue(kt.contains("webView.destroy()"))
    assertTrue(kt.contains("MAX_LOG_LINES = 300"))
    assertTrue(kt.contains("打开预览"))
    assertTrue(kt.contains("启动"))
    assertTrue(kt.contains("停止"))
    assertTrue(kt.contains("组件管理"))
    assertTrue(kt.contains("自定义安装"))
    assertTrue(kt.contains("ComponentCatalog"))
    assertTrue(kt.contains("UbuntuComponentManager"))
    assertTrue(kt.contains("UbuntuComponentManager.isBusy()"))
    assertTrue(kt.contains("AlertDialog"))
  }

  @Test
  fun mainActivityUsesCustomPort() {
    val kt = UbuntuServiceTemplateSources.mainActivityKotlin(pkg, "App", 9090)
    assertTrue(kt.contains("http://127.0.0.1:9090/"))
    assertFalse(kt.contains("http://127.0.0.1:8080/"))
  }

  @Test
  fun readmeCoversEditingBuildBehaviorLimitationsAndLicenses() {
    val text = UbuntuServiceTemplateSources.readme("MyUbuntuApp", pkg, 8080)

    assertTrue(text.isNotBlank())
    assertTrue(text.contains("MyUbuntuApp"))
    assertTrue(text.contains(pkg))
    assertTrue(text.contains("app/src/main/assets/site/index.php"))
    assertTrue(text.contains("http://127.0.0.1:8080/"))
    assertTrue(text.contains("./gradlew :app:assembleArm64Debug"))
    assertTrue(text.contains("./gradlew :app:assembleV7aDebug"))
    assertTrue(text.contains("proot"))
    assertTrue(text.contains("前台服务"))
    assertTrue(text.contains("离线"))
    assertTrue(text.contains("组件下载与自定义安装"))
    assertTrue(text.contains("自定义安装"))
    assertTrue(text.contains("Nginx"))
    assertTrue(text.contains("许可证"))
  }
}
