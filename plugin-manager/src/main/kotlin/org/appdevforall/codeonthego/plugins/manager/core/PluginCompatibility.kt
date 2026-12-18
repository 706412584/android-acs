package org.appdevforall.codeonthego.plugins.manager.core

import org.appdevforall.codeonthego.plugins.manager.loaders.PluginManifest

/**
 * 01 P4 兼容治理：插件 `min_ide_version` / `max_ide_version` 与 `plugin.dependencies` 的强制判定。
 *
 * <p>版本比较是纯数字段比较（忽略 `+` 构建元数据与 `-` 预发布后缀），因此 ACS 的
 * `1.0.0+gh.r05-local` 与插件声明的 `1.0.0` 兼容；`min_ide_version` 为空按不限制处理，
 * `max_ide_version` 为空表示无上限。依赖缺失只阻止**启用**（激活）并给出原因，不删除插件文件。
 */
object PluginCompatibility {
  sealed interface Result {
    data object Compatible : Result

    data class Incompatible(
        val reason: String,
    ) : Result
  }

  /**
   * Checks [manifest]'s declared IDE version range against [hostVersion].
   *
   * @return [Result.Compatible], or [Result.Incompatible] with a user-readable reason naming both
   *   the required and the current version.
   */
  fun checkHost(
      manifest: PluginManifest,
      hostVersion: String,
  ): Result {
    val min = manifest.minIdeVersion.trim()
    if (min.isNotEmpty() && compareVersions(hostVersion, min) < 0) {
      return Result.Incompatible("requires IDE $min or newer (current $hostVersion)")
    }
    val max = manifest.maxIdeVersion?.trim().orEmpty()
    if (max.isNotEmpty() && compareVersions(hostVersion, max) > 0) {
      return Result.Incompatible("requires IDE $max or older (current $hostVersion)")
    }
    return Result.Compatible
  }

  /**
   * Dependency ids declared by [manifest] that are not present in [enabledPluginIds]. Blank
   * entries and self-references are ignored.
   */
  fun missingDependencies(
      manifest: PluginManifest,
      enabledPluginIds: Set<String>,
  ): List<String> =
      manifest.dependencies
          .map { it.trim() }
          .filter { it.isNotEmpty() && it != manifest.id && it !in enabledPluginIds }
          .distinct()

  /**
   * Compares two dotted version strings numerically (`26.5 < 26.42`, `1.2 == 1.2.0`). Build
   * metadata (`+...`) and pre-release suffixes (`-...`) are ignored; non-numeric segments compare
   * by their leading digits (a segment without digits counts as 0).
   */
  fun compareVersions(
      a: String,
      b: String,
  ): Int {
    val left = versionSegments(a)
    val right = versionSegments(b)
    for (i in 0 until maxOf(left.size, right.size)) {
      val l = left.getOrElse(i) { 0 }
      val r = right.getOrElse(i) { 0 }
      if (l != r) return l.compareTo(r)
    }
    return 0
  }

  private fun versionSegments(version: String): List<Int> {
    val core =
        version.trim().removePrefix("v").removePrefix("V").substringBefore('+').substringBefore('-')
    if (core.isEmpty()) return listOf(0)
    return core.split('.').map { segment ->
      Regex("\\d+").find(segment)?.value?.toIntOrNull() ?: 0
    }
  }
}
