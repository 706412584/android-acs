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

package com.tom.rv2ide.utils

import android.content.Context
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import java.io.File

/**
 * Ubuntu rootfs 下载源的模式（偏好键 `ubuntu_mirror_mode`，保存在 `ai_agent_tools`）。
 *
 * <p>可选值：`auto` / `tsinghua` / `aliyun` / `huawei` / `github_gitee`。
 * 指定某一镜像时把它排到首位，其余镜像按默认顺序跟随；`github_gitee` 不返回任何
 * cdimage 源，让调用方只走 GitHub/Gitee 兜底副本。
 */
object UbuntuMirrorConfig {

  private const val PREFS_NAME = "ai_agent_tools"
  const val PREF_KEY = "ubuntu_mirror_mode"

  const val MODE_AUTO = "auto"
  const val MODE_TSINGHUA = "tsinghua"
  const val MODE_ALIYUN = "aliyun"
  const val MODE_HUAWEI = "huawei"
  const val MODE_GITHUB_GITEE = "github_gitee"

  val MODES: List<String> =
      listOf(MODE_AUTO, MODE_TSINGHUA, MODE_ALIYUN, MODE_HUAWEI, MODE_GITHUB_GITEE)

  @JvmStatic
  fun normalizeMode(mode: String?): String = if (mode != null && mode in MODES) mode else MODE_AUTO

  @JvmStatic
  fun mirrorMode(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    return normalizeMode(prefs.getString(PREF_KEY, MODE_AUTO))
  }

  @JvmStatic
  fun setMirrorMode(context: Context, mode: String) {
    val normalized = normalizeMode(mode)
    context
        .applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(PREF_KEY, normalized)
        .apply()
  }

  private fun preferredHostKey(mode: String): String? =
      when (normalizeMode(mode)) {
        MODE_TSINGHUA -> "tsinghua"
        MODE_ALIYUN -> "aliyun"
        MODE_HUAWEI -> "huawei"
        else -> null
      }

  /**
   * 按模式给镜像源排序：指定镜像的源排到最前，其余保持原顺序。
   * `github_gitee` 返回空列表（跳过 cdimage，仅走兜底源）。
   */
  @JvmStatic
  fun orderSources(
      sources: List<RootfsInstaller.Source>,
      mode: String,
  ): List<RootfsInstaller.Source> {
    val normalized = normalizeMode(mode)
    if (normalized == MODE_GITHUB_GITEE) return emptyList()
    if (normalized == MODE_AUTO) return sources
    val key = preferredHostKey(normalized) ?: return sources
    val (preferred, others) =
        sources.partition { RootfsInstaller.hostOf(it.url).contains(key, ignoreCase = true) }
    return preferred + others
  }

  /** 按模式给 host 列表排序（测试与 apt 换源共用）。 */
  @JvmStatic
  fun orderHosts(hosts: List<String>, mode: String): List<String> {
    val normalized = normalizeMode(mode)
    if (normalized == MODE_AUTO || normalized == MODE_GITHUB_GITEE) return hosts
    val key = preferredHostKey(normalized) ?: return hosts
    val (preferred, others) = hosts.partition { it.contains(key, ignoreCase = true) }
    return preferred + others
  }

  /** 当前模式对应的 Ubuntu cdimage 下载源（含 sha256 与 apt 镜像主机）。 */
  @JvmStatic
  fun cdimageSources(abi: String, context: Context): List<RootfsInstaller.Source> =
      orderSources(RootfsInstaller.cdimageSources(abi), mirrorMode(context))

  /** 纯函数版本：指定模式构造 cdimage 源顺序（无需 Context，便于单测）。 */
  @JvmStatic
  fun cdimageSourcesForMode(abi: String, mode: String): List<RootfsInstaller.Source> =
      orderSources(RootfsInstaller.cdimageSources(abi), mode)

  /** apt 软件源候选主机，按当前镜像模式排序。 */
  @JvmStatic
  fun aptMirrorHosts(context: Context): List<String> {
    val hosts = UbuntuBase.CDIMAGE_MIRRORS.map { RootfsInstaller.hostOf(it) }
    return orderHosts(hosts, mirrorMode(context))
  }

  /** 离线 rootfs 缓存路径：`filesDir/linux/cache/<abi>/<sha>.tar.gz`。 */
  @JvmStatic
  fun offlineCacheFile(context: Context, abi: String): File =
      offlineCacheFileIn(UbuntuRootfsRegistry.linuxDir(context), abi)

  @JvmStatic
  fun offlineCacheFileIn(linuxDir: File, abi: String): File =
      File(linuxDir, "cache/$abi/${UbuntuBase.sha256(abi)}.tar.gz")
}
