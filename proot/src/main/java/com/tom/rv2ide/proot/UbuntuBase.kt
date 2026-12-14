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

package com.tom.rv2ide.proot

/**
 * 固定版本的 Ubuntu base rootfs：文件名、sha256 与官方镜像。
 *
 * <p><b>为什么固定版本而不是每次取最新</b>：sha256 钉死在这里，下载来的内容对不上就不落位，
 * 镜像被劫持或缓存了坏文件都不会被用上。Ubuntu cdimage 只保留最近几个点版本，
 * 上游清理后由 GitHub 与 Gitee 上的同名副本兜底，所以固定版本不会因为上游更新而失效。
 *
 * <p><b>选 26.04 LTS</b>：软件源维护到 2031 年，rootfs 固定一次可以用得久。
 * 升级时改这里的三处（[VERSION]、[SERIES]、[sha256]）并同步更新两侧的兜底副本。
 */
object UbuntuBase {

  const val VERSION = "26.04.1"
  const val SERIES = "26.04"

  private const val RELEASE_DIR = "ubuntu-base/releases/$SERIES/release"

  /**
   * 下载时自报身份。
   *
   * <p>不能用浏览器型 UA（以 `Mozilla/5.0` 开头）：清华镜像会返回 403。实测工具型 UA
   * 在清华、阿里云、华为云和官方 cdimage 上都放行（2026-12-14）。
   */
  const val USER_AGENT = "AndroidCodeStudio/1.0 (Android; Linux container manager)"

  /** Ubuntu cdimage 的国内镜像，按顺序尝试。 */
  val CDIMAGE_MIRRORS: List<String> =
      listOf(
          "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage",
          "https://mirrors.aliyun.com/ubuntu-cdimage",
          "https://repo.huaweicloud.com/ubuntu-cdimage",
      )

  /** apt 软件源所在的仓库名。arm64 与 armhf 的包在 `ubuntu-ports`，只有 amd64 和 i386 在 `ubuntu`。 */
  const val APT_REPO = "ubuntu-ports"

  fun fileName(abi: String): String = "ubuntu-base-$VERSION-base-$abi.tar.gz"

  /** sha256 取自各镜像一致的 `SHA256SUMS`。 */
  fun sha256(abi: String): String =
      when (abi) {
        "arm64" -> "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd"
        "armhf" -> "a40848e9c4ed72c22bdcb6a7bc9832e1ca8a30e5a3e2a0543dc56ed14e2e38b7"
        else -> throw IllegalArgumentException("不支持的 Ubuntu 架构：$abi")
      }

  fun cdimageUrls(abi: String): List<String> =
      CDIMAGE_MIRRORS.map { "$it/$RELEASE_DIR/${fileName(abi)}" }
}
