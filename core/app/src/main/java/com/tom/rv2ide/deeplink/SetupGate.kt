/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.deeplink

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.tom.rv2ide.fragments.onboarding.PermissionsFragment
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.FileUtil
import java.io.File

/**
 * IDE 是否已完成初始化：有 JDK、有 SDK、且有访问权限。
 *
 * <p>由 [com.tom.rv2ide.activities.DeepLinkActivity] 调用：未初始化时链接应被引导回
 * SplashActivity/Onboarding，而不是绕过引导直接进入无法构建的编辑器。
 *
 * <p>与 OnboardingActivity 的判据刻意不同：那边可以等 JDK provider 加载完成并校验，
 * 这边必须在冷启动主线程立刻回答，因此读磁盘判断。
 */
fun Context.isIdeSetupComplete(): Boolean =
    isJdkInstalledOnDisk() &&
        androidSdkHome(this).exists() &&
        PermissionsFragment.areAllPermissionsGranted(this)

/**
 * 磁盘上是否存在 JDK：`<prefix>/lib/jvm` 是目录且非空。
 *
 * <p>不查 `IJdkDistributionProvider.installedDistributions`——它是内存态，冷启动时 loader
 * 协程可能还没跑完，会误判“未初始化”并丢弃有效链接。
 */
private fun Context.isJdkInstalledOnDisk(): Boolean {
  val jvmDir = File(jdkInstallPrefix(this), "lib/jvm")
  return jvmDir.isDirectory && (jvmDir.list()?.isNotEmpty() == true)
}

/**
 * [Environment.PREFIX]；未赋值（测试/异常启动）时回退到 init 会使用的 `<filesDir>/usr`。
 */
@VisibleForTesting
internal fun jdkInstallPrefix(context: Context): File =
    Environment.PREFIX ?: File(Environment.ROOT ?: context.filesDir, "usr")

/**
 * [Environment.ANDROID_HOME]；未赋值时回退到 `<home>/android-sdk`。
 */
@VisibleForTesting
internal fun androidSdkHome(context: Context): File =
    Environment.ANDROID_HOME
        ?: File(Environment.HOME ?: File(Environment.ROOT ?: context.filesDir, "home"), "android-sdk")

/**
 * [Environment.PROJECTS_DIR]；未赋值时回退到 `<external>/AndroidIDEProjects`（与 Environment.init 一致）。
 */
fun projectsRoot(): File =
    Environment.PROJECTS_DIR ?: File(FileUtil.getExternalStorageDir(), Environment.PROJECTS_FOLDER)
