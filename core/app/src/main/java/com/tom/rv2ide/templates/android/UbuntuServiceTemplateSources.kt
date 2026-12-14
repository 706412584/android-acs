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

/**
 * Ubuntu 服务 App（PHP Web）模板的文本生成器。
 *
 * 纯 Kotlin 字符串生成，不依赖 Android Context，便于在 JVM 上单测。
 * 生成的工程使用 Kotlin DSL（`build.gradle.kts`）、按 ABI 分为 `arm64` / `v7a`
 * 两个 productFlavor，并自带 `:proot` 与 `:ubuntuservice` 两个库模块。
 */
object UbuntuServiceTemplateSources {

  const val TEMPLATE_ASSET_ROOT = "UbuntuServiceTemplate"
  const val TEMPLATE_DISPLAY_NAME = "Ubuntu 服务 App（PHP Web）"
  const val SITE_INDEX_ASSET = "$TEMPLATE_ASSET_ROOT/site/index.php"
  const val SERVICE_PROPERTIES_ASSET = "$TEMPLATE_ASSET_ROOT/service.properties"

  /** 生成工程使用的 targetSdk（与 [AppGradleParams.targetSdk] 默认值一致）。 */
  const val TARGET_SDK = 34

  data class AppGradleParams(
      val packageId: String,
      val compileSdk: Int,
      val compileSdkMinor: Int? = null,
      val minSdk: Int,
      val targetSdk: Int = 34,
      val versionCode: Int = 1,
      val versionName: String = "1.0",
      val buildToolsVersion: String? = null,
  )

  /** 生成 `app/build.gradle.kts`。 */
  fun appBuildGradleKts(params: AppGradleParams): String {
    val sdkExtra = buildString {
      params.compileSdkMinor?.let { append("\n    compileSdkMinor = ").append(it) }
      params.buildToolsVersion?.takeIf { it.isNotBlank() }?.let { version ->
        append("\n    buildToolsVersion = \"")
            .append(escapeKotlinString(version))
            .append('"')
      }
    }
    return """
        plugins {
            alias(libs.plugins.android.application)
            alias(libs.plugins.kotlin.android)
        }

        android {
            namespace = "${escapeKotlinString(params.packageId)}"
            compileSdk = ${params.compileSdk}@SDK_EXTRA@

            defaultConfig {
                applicationId = "${escapeKotlinString(params.packageId)}"
                minSdk = ${params.minSdk}
                targetSdk = ${params.targetSdk}
                versionCode = ${params.versionCode}
                versionName = "${escapeKotlinString(params.versionName)}"
            }

            flavorDimensions += "abi"
            productFlavors {
                create("arm64") {
                    dimension = "abi"
                    ndk {
                        abiFilters += "arm64-v8a"
                    }
                }
                create("v7a") {
                    dimension = "abi"
                    ndk {
                        abiFilters += "armeabi-v7a"
                    }
                }
            }

            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }

            kotlin {
                compilerOptions {
                    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
                }
            }

            packaging {
                jniLibs {
                    useLegacyPackaging = true
                    keepDebugSymbols += listOf("**/libproot.so", "**/libproot-loader.so", "**/libproot-loader32.so", "**/libtalloc.so", "**/libandroid-shmem.so")
                }
            }

            androidResources {
                noCompress += listOf("bin")
            }
        }

        dependencies {
            implementation(project(":ubuntuservice"))
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.appcompat)
            implementation(libs.material)
            implementation(libs.androidx.constraintlayout)
        }
    """
        .trimIndent()
        .replace("@SDK_EXTRA@", sdkExtra) + "\n"
  }

  /** 生成独立 `:proot` 库模块的 `build.gradle.kts`。 */
  fun prootModuleBuildGradleKts(
      compileSdk: Int,
      compileSdkMinor: Int?,
      minSdk: Int = 26,
  ): String =
      libraryModuleBuildGradleKts(
          namespace = "com.tom.rv2ide.proot",
          compileSdk = compileSdk,
          compileSdkMinor = compileSdkMinor,
          minSdk = minSdk,
          dependencies =
              listOf(
                  "implementation(\"org.apache.commons:commons-compress:1.21\")",
                  "implementation(\"androidx.annotation:annotation:1.7.1\")",
              ),
      )

  /** 生成独立 `:ubuntuservice` 库模块的 `build.gradle.kts`。 */
  fun ubuntuserviceModuleBuildGradleKts(
      compileSdk: Int,
      compileSdkMinor: Int?,
      minSdk: Int = 26,
  ): String =
      libraryModuleBuildGradleKts(
          namespace = "com.tom.rv2ide.ubuntuservice",
          compileSdk = compileSdk,
          compileSdkMinor = compileSdkMinor,
          minSdk = minSdk,
          dependencies = listOf("api(project(\":proot\"))"),
      )

  private fun libraryModuleBuildGradleKts(
      namespace: String,
      compileSdk: Int,
      compileSdkMinor: Int?,
      minSdk: Int,
      dependencies: List<String>,
  ): String {
    val sdkExtra = compileSdkMinor?.let { "\n    compileSdkMinor = $it" }.orEmpty()
    val depLines = dependencies.joinToString("\n") { "    $it" }
    return """
        plugins {
            alias(libs.plugins.android.library)
            alias(libs.plugins.kotlin.android)
        }

        android {
            namespace = "${escapeKotlinString(namespace)}"
            compileSdk = $compileSdk@SDK_EXTRA@

            defaultConfig {
                minSdk = $minSdk
            }

            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }

            kotlin {
                compilerOptions {
                    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
                }
            }
        }

        dependencies {
        @DEPS@
        }
    """
        .trimIndent()
        .replace("@SDK_EXTRA@", sdkExtra)
        .replace("@DEPS@", depLines) + "\n"
  }

  /** 生成应用模块的 `AndroidManifest.xml`。 */
  fun manifestXml(): String =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <manifest xmlns:android="http://schemas.android.com/apk/res/android">
          <uses-permission android:name="android.permission.INTERNET" />
          <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
          <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
          <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
          <uses-permission android:name="android.permission.WAKE_LOCK" />

          <application
              android:allowBackup="true"
              android:icon="@mipmap/ic_launcher"
              android:label="@string/app_name"
              android:roundIcon="@mipmap/ic_launcher_round"
              android:supportsRtl="true"
              android:theme="@style/AppTheme"
              android:usesCleartextTraffic="true">
              <activity
                  android:name=".MainActivity"
                  android:exported="true">
                  <intent-filter>
                      <action android:name="android.intent.action.MAIN" />
                      <category android:name="android.intent.category.LAUNCHER" />
                  </intent-filter>
              </activity>

              <service
                  android:name="com.tom.rv2ide.ubuntuservice.UbuntuServerService"
                  android:exported="false"
                  android:foregroundServiceType="specialUse">
                  <meta-data
                      android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                      android:value="local_ubuntu_service" />
              </service>
          </application>
      </manifest>
      """
          .trimIndent() + "\n"

  /** 生成应用模块的 `MainActivity.kt`（全代码 UI，不依赖 XML 布局）。 */
  fun mainActivityKotlin(packageId: String, appDisplayName: String, port: Int = 8080): String {
    val titleLiteral = escapeKotlinString(appDisplayName)
    return """
      package $packageId

      import android.Manifest
      import android.content.*
      import android.content.pm.PackageManager
      import android.graphics.Typeface
      import android.os.Build
      import android.os.Bundle
      import android.os.IBinder
      import android.view.ViewGroup
      import android.webkit.WebView
      import android.widget.*
      import androidx.appcompat.app.AppCompatActivity
      import com.tom.rv2ide.ubuntuservice.*

      class MainActivity : AppCompatActivity(), UbuntuServiceListener {

          private lateinit var statusView: TextView
          private lateinit var logView: TextView
          private lateinit var webView: WebView

          private var service: UbuntuServerService? = null
          private var bound = false
          private var lastLoadedUrl: String? = null

          private val pageUrl = "http://127.0.0.1:$port/"
          private val logLines = mutableListOf<String>()

          private val connection = object : ServiceConnection {
              override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                  val localBinder = binder as? UbuntuServerService.LocalBinder ?: return
                  val server = localBinder.getService()
                  service = server
                  server.addListener(this@MainActivity)
                  logLines.clear()
                  logView.text = ""
                  server.currentLog().forEach { appendLog(it) }
                  applyState(server.currentState(), server.currentMessage())
              }

              override fun onServiceDisconnected(name: ComponentName?) {
                  service?.removeListener(this@MainActivity)
                  service = null
                  applyState(ServiceSupervisor.State.STOPPED, "服务连接已断开")
              }
          }

          override fun onCreate(savedInstanceState: Bundle?) {
              super.onCreate(savedInstanceState)
              title = APP_TITLE

              statusView = TextView(this).apply {
                  textSize = 16f
                  setPadding(24, 24, 24, 8)
                  text = "状态：未连接"
              }

              logView = TextView(this).apply {
                  typeface = Typeface.MONOSPACE
                  textSize = 11f
                  setTextIsSelectable(true)
                  setPadding(24, 8, 24, 8)
              }

              val startButton = Button(this).apply {
                  text = "启动"
                  setOnClickListener {
                      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                          checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                              PackageManager.PERMISSION_GRANTED
                      ) {
                          requestPermissions(
                              arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                              REQUEST_POST_NOTIFICATIONS,
                          )
                      }
                      UbuntuServerService.requestStart(this@MainActivity)
                  }
              }

              val stopButton = Button(this).apply {
                  text = "停止"
                  setOnClickListener {
                      service?.requestStopFromClient() ?: UbuntuServerService.requestStop(this@MainActivity)
                  }
              }

              val previewButton = Button(this).apply {
                  text = "打开预览"
                  setOnClickListener { loadPreview() }
              }

              val buttonRow = LinearLayout(this).apply {
                  orientation = LinearLayout.HORIZONTAL
                  addView(
                      startButton,
                      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                  )
                  addView(
                      stopButton,
                      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                  )
                  addView(
                      previewButton,
                      LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                  )
              }

              webView = WebView(this).apply {
                  settings.javaScriptEnabled = true
                  settings.domStorageEnabled = true
              }

              val root = LinearLayout(this).apply {
                  orientation = LinearLayout.VERTICAL
                  addView(
                      statusView,
                      LinearLayout.LayoutParams(
                          ViewGroup.LayoutParams.MATCH_PARENT,
                          ViewGroup.LayoutParams.WRAP_CONTENT,
                      ),
                  )
                  addView(
                      buttonRow,
                      LinearLayout.LayoutParams(
                          ViewGroup.LayoutParams.MATCH_PARENT,
                          ViewGroup.LayoutParams.WRAP_CONTENT,
                      ),
                  )
                  addView(
                      logView,
                      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.35f),
                  )
                  addView(
                      webView,
                      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.65f),
                  )
              }
              setContentView(root)
          }

          override fun onStart() {
              super.onStart()
              if (!bound) {
                  bound = bindService(Intent(this, UbuntuServerService::class.java), connection, Context.BIND_AUTO_CREATE)
              }
          }

          override fun onStop() {
              if (bound) {
                  service?.removeListener(this)
                  try {
                      unbindService(connection)
                  } catch (_: IllegalArgumentException) {
                  }
                  bound = false
                  service = null
              }
              super.onStop()
          }

          override fun onDestroy() {
              if (bound) {
                  service?.removeListener(this)
                  try {
                      unbindService(connection)
                  } catch (_: IllegalArgumentException) {
                  }
                  bound = false
                  service = null
              }
              if (::webView.isInitialized) {
                  webView.destroy()
              }
              super.onDestroy()
          }

          override fun onUbuntuServiceState(state: ServiceSupervisor.State, message: String?) {
              runOnUiThread { applyState(state, message) }
          }

          override fun onUbuntuServiceLog(line: String) {
              runOnUiThread { appendLog(line) }
          }

          private fun applyState(state: ServiceSupervisor.State, message: String?) {
              val stateLabel = when (state) {
                  ServiceSupervisor.State.STOPPED -> "已停止"
                  ServiceSupervisor.State.INSTALLING -> "正在安装"
                  ServiceSupervisor.State.STARTING -> "正在启动"
                  ServiceSupervisor.State.RUNNING -> "运行中"
                  ServiceSupervisor.State.STOPPING -> "正在停止"
                  ServiceSupervisor.State.FAILED -> "失败"
              }
              statusView.text =
                  if (message.isNullOrBlank()) {
                      "状态：" + stateLabel
                  } else {
                      "状态：" + stateLabel + "\n" + message
                  }

              if (state == ServiceSupervisor.State.RUNNING) {
                  if (lastLoadedUrl != pageUrl) {
                      loadPreview()
                  }
              } else {
                  lastLoadedUrl = null
              }
          }

          private fun loadPreview() {
              lastLoadedUrl = pageUrl
              webView.loadUrl(pageUrl)
          }

          private fun appendLog(line: String) {
              logLines.add(line)
              while (logLines.size > MAX_LOG_LINES) {
                  logLines.removeAt(0)
              }
              logView.text = logLines.joinToString("\n")
          }

          companion object {
              private const val REQUEST_POST_NOTIFICATIONS = 1001
              private const val MAX_LOG_LINES = 300
              private const val APP_TITLE = "$titleLiteral"
          }
      }
    """
        .trimIndent() + "\n"
  }

  /** 生成工程根目录的中文 `README.md`。 */
  fun readme(projectName: String, packageId: String, port: Int = 8080): String =
      """
      # $projectName

      由 **AndroidIDE-ACS** 的「Ubuntu 服务 App（PHP Web）」模板生成的独立 Android 工程。
      包名为 `$packageId`。工程自带 `proot` 与 Ubuntu 26.04 + PHP 运行时，不依赖 AndroidIDE-ACS，
      编译出的 APK 可以离线解压内置 rootfs，并在本机启动 PHP Web 服务。

      ## 修改站点

      站点源码位于：

      ```
      app/src/main/assets/site/index.php
      ```

      直接编辑 `index.php`（或在该目录添加其他 PHP/静态文件）即可；首次启动或服务启动时，
      应用会把 `assets/site/` 同步到运行环境的 `/var/www/html`。页面默认监听
      `http://127.0.0.1:$port/`。

      服务配置在 `app/src/main/assets/service.properties`（端口、启动命令、站点目录等）。

      ## 构建

      生成的工程使用 Kotlin DSL，并按 ABI 分为 `arm64` / `v7a` 两个 flavor：

      ```bash
      # arm64-v8a
      ./gradlew :app:assembleArm64Debug

      # armeabi-v7a
      ./gradlew :app:assembleV7aDebug
      ```

      也可以用 AndroidIDE-ACS 打开工程后点击构建。产物位于
      `app/build/outputs/apk/<flavor>/debug/`。Release 构建请按自己的签名配置调整。

      ## 服务行为

      - 界面上的「启动」会启动前台服务 `UbuntuServerService`；Android 13+ 会申请通知权限。
      - 首次启动会把 APK 内置的 `ubuntu-rootfs.bin`（gzip tar）校验并解压到应用私有目录，**无需联网**。
      - 服务通过 `proot` 启动 Ubuntu 内的 `php -S 127.0.0.1:$port -t /var/www/html`。
      - 「打开预览」在 WebView 中打开 `http://127.0.0.1:$port/`，进入 `RUNNING` 状态时也会自动加载。
      - 「停止」会停止服务并清理 proot 进程树；界面底部实时显示服务日志（保留最近 300 行）。

      ## 限制

      - `proot` 是用户态模拟，**不是 root**，不提供内核级隔离；不要把不可信代码当作强沙箱运行。
      - 常驻依赖前台服务，系统在极端内存/省电策略下仍可能结束它；首次解压 rootfs 需要时间和存储空间。
      - rootfs 与原生库仅支持 `arm64-v8a` 和 `armeabi-v7a` 两种 ABI。
      - 服务只监听本机回环地址 `127.0.0.1`，默认不对外网开放。

      ## 许可证与来源

      - proot：GPL-2.0-or-later；talloc：LGPL-3.0-or-later；libandroid-shmem：BSD-3-Clause。
        相关二进制来源与校验值见工程根目录的 `NOTICE-proot.txt`。
      - Ubuntu 系统组件与 PHP 遵循各自上游许可证（含 Ubuntu 各软件包许可证与 PHP License）。
      - `commons-compress` 与 AndroidX 组件遵循 Apache-2.0。
      """
          .trimIndent() + "\n"

  private fun escapeKotlinString(value: String): String = buildString(value.length) {
    for (ch in value) {
      when (ch) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '$' -> append("\\\$")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else ->
            if (ch.code < 0x20) {
              append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
              append(ch)
            }
      }
    }
  }
}

typealias AppGradleParams = UbuntuServiceTemplateSources.AppGradleParams
