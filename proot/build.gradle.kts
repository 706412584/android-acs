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

/*
 * PRoot 容器运行时：proot 的启动参数与环境变量、Ubuntu rootfs 的解压与初始化、
 * /proc 替身文件、进程树清理。
 *
 * **本模块不得依赖任何 ACS 模块和 assistant 模块。** IDE（core/app）与独立助手
 * （assistant/termux）共用这一份实现；它一旦依赖任何一侧，都会把那一侧的底座
 * 拖进另一侧。
 *
 * proot 全套以 `lib*.so` 的形式放在 jniLibs：`nativeLibraryDir` 是 App 私有目录里
 * 唯一允许 execve 的位置（targetSdk 29+ 的 W^X 会拒绝执行 filesDir 下的文件）。
 * 这些文件是可执行程序而不是共享库，改名只是为了通过安装器的文件名规则。
 * 来源与 sha256 见 `NOTICE-proot.txt`。
 */

import com.tom.rv2ide.build.config.BuildConfig

plugins {
  id("com.android.library")
  id("kotlin-android")
}

android {
  namespace = "com.tom.rv2ide.proot"

  compileSdk = BuildConfig.compileSdk
  // 平台目录带 minor（android-37.2），只写 37 会被 AGP 解析成不存在的 android-37。
  compileSdkMinor = BuildConfig.compileSdkMinor

  defaultConfig {
    minSdk = 26
  }

  compileOptions {
    sourceCompatibility = BuildConfig.javaVersion
    targetCompatibility = BuildConfig.javaVersion
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
  }
}

dependencies {
  implementation(libs.common.kotlin)
  implementation(libs.androidx.annotation)

  // tar.gz 解压：Android 框架没有 tar 解析（只有 toybox 的 tar 命令，
  // 旧版本选项不全且要额外 spawn 进程）。
  implementation("org.apache.commons:commons-compress:1.21")

  testImplementation(libs.tests.junit)
}
