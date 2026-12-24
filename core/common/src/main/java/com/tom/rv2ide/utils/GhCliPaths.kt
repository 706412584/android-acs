/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.utils

import java.io.File

/**
 * 按需下载的 GitHub CLI（`gh`）二进制的安装布局。
 *
 * <p>放在 `core/common` 是因为安装器在 `core/app`（`GhCliInstaller`），而 Ubuntu 终端会话在
 * `termux/application`（`UbuntuSessions`）也要把它绑定进容器——两个模块都依赖本模块。
 *
 * <p>官方静态构建只能在 proot Ubuntu（glibc）里运行，Android bionic 下缺
 * `/etc/resolv.conf` 与 CA 路径（详见 `docs/gh-cli-integration-study.md`）。二进制落在
 * App 私有目录（targetSdk 28 允许执行），不随 APK 打包、不写进 rootfs。
 */
object GhCliPaths {
  /** 下载的 gh 版本；升级时换版本目录与 ReleaseAssets 里的文件名/sha256。 */
  const val VERSION = "2.108.0"

  /** `filesDir` 下的安装根目录名。 */
  const val DIR_NAME = "gh"

  /** 容器内可见的路径（proot 单文件绑定到 `/usr/local/bin/gh`，PATH 已含该目录）。 */
  const val GUEST_BIN = "/usr/local/bin/gh"

  /** 版本目录：`filesDir/gh/<version>`；整体替换避免新旧文件混用。 */
  @JvmStatic fun installDir(filesDir: File): File = File(File(filesDir, DIR_NAME), VERSION)

  @JvmStatic fun binary(filesDir: File): File = File(installDir(filesDir), "gh")

  /** 随包解出的 MIT LICENSE（分发合规要求保留版权与许可声明）。 */
  @JvmStatic fun license(filesDir: File): File = File(installDir(filesDir), "LICENSE")

  /** 二进制存在且非空即视为已安装。 */
  @JvmStatic
  fun isInstalled(filesDir: File): Boolean = binary(filesDir).let { it.isFile && it.length() > 0L }

  /** 已安装时返回宿主上的绝对路径（供 proot 绑定）；未安装返回 null。 */
  @JvmStatic
  fun bindingHost(filesDir: File): String? = if (isInstalled(filesDir)) binary(filesDir).absolutePath else null
}
