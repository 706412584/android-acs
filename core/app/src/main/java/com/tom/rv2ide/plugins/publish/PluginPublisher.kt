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
package com.tom.rv2ide.plugins.publish

import android.content.Context
import com.tom.rv2ide.github.GitHubTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.slf4j.LoggerFactory
import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * 插件包内 `plugin.json` 里投稿/审核关心的字段（与 android-acs-plugins 的
 * `tools/validate.py` / `tools/build_index.py` 对齐）。
 */
data class PluginSubmissionManifest(
  val id: String,
  val name: String,
  val version: String,
  val description: String,
  val author: String,
  val mainClass: String,
  val nameZh: String? = null,
  val descriptionZh: String? = null,
) {
  companion object {
    fun parse(json: String): Result<PluginSubmissionManifest> =
      runCatching {
        val o = JSONObject(json)
        PluginSubmissionManifest(
          id = o.optString("id").trim(),
          name = o.optString("name").trim(),
          version = o.optString("version").trim(),
          description = o.optString("description").trim(),
          author = o.optString("author").trim(),
          mainClass = o.optString("main_class").trim(),
          nameZh = o.optString("name_zh").takeIf { it.isNotBlank() },
          descriptionZh = o.optString("description_zh").takeIf { it.isNotBlank() },
        )
      }
  }
}

/**
 * 把 `.cgp` 插件包提交成上游 `android-acs-plugins` 仓库的一个 PR。
 *
 * <p>目标仓库与插件市场读的是同一个（[PluginMarket.REPO]），提交的是
 * `plugins/<id>/plugin.json` 与 `plugins/<id>/<name>.cgp`；`index.json` 由仓库的
 * `build-index.yml` 在合并到 master 时生成，PR 里不碰它。
 *
 * <p>令牌从 [GitHubTokenStore] 取；本文件不接收令牌参数，也不把它写进日志。
 */
object PluginPublisher {
  private val log = LoggerFactory.getLogger(PluginPublisher::class.java)

  /** 与 `tools/validate.py` 的 MAX_BYTES 一致。 */
  internal const val MAX_PACKAGE_BYTES = 20L * 1024 * 1024

  internal const val UPSTREAM_OWNER = "706412584"
  internal const val UPSTREAM_REPO = "android-acs-plugins"

  /** 投稿分支名前缀（`submission/<id>-<version>`）；审核页靠它从 PR 分支反查插件 id。 */
  internal const val BRANCH_PREFIX = "submission"

  internal val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
  internal val VERSION_REGEX = Regex("^\\d+(?:\\.\\d+)*(?:[-+][0-9A-Za-z.-]+)?$")

  data class PublishOutcome(
    val prUrl: String,
    val prExisted: Boolean,
  )

  internal data class PackageFiles(
    val manifest: PluginSubmissionManifest,
    val manifestJson: ByteArray,
    val packageName: String,
    val packageBytes: ByteArray,
    val totalBytes: Long,
  )

  /**
   * 已发布版本（上游 `plugins/<id>/plugin.json` 里的 version）；没有或未登录返回 null。
   */
  suspend fun publishedVersion(
    context: Context,
    id: String,
  ): String? {
    val token = GitHubTokenStore.token(context) ?: return null
    if (!ID_REGEX.matches(id)) return null
    val text =
      GitHubApi.fileText(
        token,
        UPSTREAM_OWNER,
        UPSTREAM_REPO,
        "plugins/$id/plugin.json",
        "master",
      ) ?: return null
    return runCatching { PluginSubmissionManifest.parse(text).getOrThrow().version }.getOrNull()
  }

  /**
   * 提交插件包。
   *
   * <p>流程：读包 → 本地预检 → 确保 fork 存在且就绪 → 建单个提交（更新时删除旧 `.cgp`）
   * → 开/复用 PR。
   *
   * @param packageFile `.cgp` 文件（调用方已复制到私有缓存）
   * @param originalFileName 用户选择的原始文件名（SAF 复制时文件名可能已变成临时名）
   * @param onStage 每一步的说明，直接显示给用户
   */
  suspend fun publish(
    context: Context,
    packageFile: File,
    originalFileName: String? = null,
    onStage: (String) -> Unit = {},
  ): Result<PublishOutcome> =
    withContext(Dispatchers.IO) {
      val token =
        GitHubTokenStore.token(context)
          ?: return@withContext Result.failure(IllegalStateException("请先登录 GitHub"))
      val cachedLogin = GitHubTokenStore.login(context)

      runCatching {
        onStage("正在读取插件包…")
        val pkg = readPackage(packageFile, originalFileName).getOrThrow()

        onStage("正在检查…")
        val published = publishedVersion(context, pkg.manifest.id)
        preflight(
          pkg.manifest,
          listOf("plugin.json", pkg.packageName),
          published,
          pkg.totalBytes,
        )?.let { error(it) }

        onStage("正在准备仓库（首次会自动 fork）…")
        val login =
          cachedLogin
            ?: GitHubApi.whoAmI(token).getOrThrow().also {
              GitHubTokenStore.save(
                context,
                token,
                it,
                GitHubTokenStore.scopes(context) ?: GitHubAuth.SCOPE,
              )
            }

        val upstream = GitHubApi.repoInfo(token, UPSTREAM_OWNER, UPSTREAM_REPO).getOrThrow()
        val base = upstream.defaultBranch

        val forkInfo = GitHubApi.ensureFork(token, UPSTREAM_OWNER, UPSTREAM_REPO).getOrThrow()
        val forkOwner = forkInfo.login.ifBlank { login }
        if (!GitHubApi.awaitForkReady(token, forkOwner, UPSTREAM_REPO)) {
          error("仓库 fork 还没就绪，请稍后重试")
        }
        GitHubApi.syncFork(token, forkOwner, UPSTREAM_REPO, base)

        val branch = branchName(pkg.manifest.id, pkg.manifest.version)
        onStage("正在提交…")
        val files =
          listOf(
            GitHubApi.FileEntry(
              requireNotNull(targetPath(pkg.manifest.id, "plugin.json")),
              pkg.manifestJson,
            ),
            GitHubApi.FileEntry(
              requireNotNull(targetPath(pkg.manifest.id, pkg.packageName)),
              pkg.packageBytes,
            ),
          )
        // 更新已有插件时，仓库里的旧版 .cgp 必须删掉——validate.py 要求目录下
        // 有且只有一个 .cgp。
        val existing =
          GitHubApi
            .dirFileNames(
              token,
              UPSTREAM_OWNER,
              UPSTREAM_REPO,
              "plugins/${pkg.manifest.id}",
              base,
            ).getOrDefault(emptyList())
        val deletions =
          existing
            .filter {
              // 逐字比较：Git 树大小写敏感，忽略大小写会漏删 MyPlugin.cgp vs myplugin.cgp
              it.endsWith(".cgp", ignoreCase = true) && it != pkg.packageName
            }.map { "plugins/${pkg.manifest.id}/$it" }
        GitHubApi
          .commitFiles(
            token = token,
            login = forkOwner,
            repo = UPSTREAM_REPO,
            base = base,
            branch = branch,
            files = files,
            message = commitMessage(pkg.manifest),
            deletedPaths = deletions,
          ).getOrThrow()

        onStage("正在创建 PR…")
        val head = GitHubApi.headRef(forkOwner, branch)
        val existingPr = GitHubApi.findPull(token, UPSTREAM_OWNER, UPSTREAM_REPO, head).getOrThrow()
        if (existingPr != null) {
          log.info("插件 {} 复用已有 PR", pkg.manifest.id)
          PublishOutcome(existingPr, prExisted = true)
        } else {
          val url =
            GitHubApi
              .createPull(
                token = token,
                owner = UPSTREAM_OWNER,
                repo = UPSTREAM_REPO,
                title = "插件投稿：${pkg.manifest.name} ${pkg.manifest.version}",
                head = head,
                base = base,
                body = prBody(pkg.manifest),
              ).getOrThrow()
          log.info("插件 {} 已提交 PR", pkg.manifest.id)
          PublishOutcome(url, prExisted = false)
        }
      }
    }

  // ───────────────────────── 读包 ─────────────────────────

  /**
   * 读出会被提交的两个文件：`plugin.json` 原文与 `.cgp` 整包字节。
   *
   * <p>与 `tools/validate.py` 同约束：zip 根目录必须有 `plugin.json`；条目路径不能
   * 是绝对路径或含 `..`；包大小 ≤ [MAX_PACKAGE_BYTES]。
   */
  internal fun readPackage(
    zip: File,
    originalFileName: String? = null,
  ): Result<PackageFiles> =
    runCatching {
      require(zip.isFile) { "插件包不存在" }
      val size = zip.length()
      if (size > MAX_PACKAGE_BYTES) {
        error("插件包太大（${size / 1024 / 1024} MB），上限 ${MAX_PACKAGE_BYTES / 1024 / 1024} MB")
      }
      val zf =
        try {
          ZipFile(zip)
        } catch (e: ZipException) {
          error("这个文件不是有效的插件包：${e.message ?: "不是 zip 格式"}。请选择 .cgp 文件")
        }
      val manifestJson: ByteArray
      val manifest: PluginSubmissionManifest
      zf.use {
        val entries = zf.entries()
        while (entries.hasMoreElements()) {
          val entry = entries.nextElement()
          val name = entry.name
          if (name.startsWith("/") || name.split('/').any { it == ".." }) {
            error("插件包内含不安全路径：$name")
          }
        }
        val manifestEntry = zf.getEntry("plugin.json") ?: error("包内缺少 plugin.json")
        manifestJson = zf.getInputStream(manifestEntry).use { it.readBytes() }
        manifest =
          PluginSubmissionManifest.parse(String(manifestJson, Charsets.UTF_8)).getOrThrow()
      }
      val fileName = packageFileName(manifest.id, originalFileName ?: zip.name)
      PackageFiles(
        manifest = manifest,
        manifestJson = manifestJson,
        packageName = fileName,
        packageBytes = zip.readBytes(),
        totalBytes = size,
      )
    }

  // ───────────────────────── 纯函数（可单测） ─────────────────────────

  /**
   * 提交前的本地检查。返回 null 表示可以提交，否则是不能提交的原因。
   *
   * @param publishedVersion 上游已有版本；null 表示首次发布
   */
  internal fun preflight(
    manifest: PluginSubmissionManifest,
    entryPaths: List<String>,
    publishedVersion: String?,
    totalBytes: Long = 0L,
  ): String? {
    val id = manifest.id
    if (id.isBlank()) return "插件包里的 plugin.json 缺少 id"
    if (!ID_REGEX.matches(id)) {
      return "插件 id 不合法（只允许字母或数字开头，后接字母、数字与 - _ .，最长 64）：$id"
    }
    if (manifest.name.isBlank()) return "插件包里的 plugin.json 缺少 name"
    if (manifest.version.isBlank()) return "插件包里的 plugin.json 缺少 version"
    if (!VERSION_REGEX.matches(manifest.version)) {
      return "version 不是语义化版本（如 1.0.0）：${manifest.version}"
    }
    if (manifest.description.isBlank()) return "插件包里的 plugin.json 缺少 description"
    if (manifest.author.isBlank()) return "插件包里的 plugin.json 缺少 author"
    if (manifest.mainClass.isBlank()) return "插件包里的 plugin.json 缺少 main_class"

    if (!entryPaths.any { it == "plugin.json" }) return "包内缺少 plugin.json"
    if (!entryPaths.any { it.endsWith(".cgp", ignoreCase = true) }) {
      return "包内缺少 .cgp 插件包"
    }

    if (publishedVersion != null &&
      !com.tom.rv2ide.plugins.market
        .isNewerVersion(manifest.version, publishedVersion)
    ) {
      return "版本必须大于已发布的 $publishedVersion（当前是 ${manifest.version}）"
    }

    if (totalBytes > MAX_PACKAGE_BYTES) {
      return "插件包太大（${totalBytes / 1024 / 1024} MB），上限 ${MAX_PACKAGE_BYTES / 1024 / 1024} MB"
    }

    entryPaths.forEach { p ->
      if (targetPath(id, p) == null) return "包内路径不安全或无法映射：$p"
    }
    return null
  }

  /**
   * 包内路径 → 仓库内路径。`plugin.json` → `plugins/<id>/plugin.json`；
   * `.cgp` 文件名 → `plugins/<id>/<name>.cgp`。其余或路径不安全返回 null。
   */
  internal fun targetPath(
    id: String,
    entry: String,
  ): String? {
    if (!ID_REGEX.matches(id)) return null
    if (entry.contains('\\')) return null
    val name = entry.replace('\\', '/')
    if (name.startsWith("/")) return null
    if (Regex("^[A-Za-z]:").containsMatchIn(name)) return null
    if (name.split('/').any { it == ".." || it == "." || it.isEmpty() }) return null

    return when {
      name == "plugin.json" -> "plugins/$id/plugin.json"
      !name.contains('/') && name.endsWith(".cgp", ignoreCase = true) -> "plugins/$id/$name"
      else -> null
    }
  }

  /** 提交用的 `.cgp` 文件名：取原始文件名的安全部分，不合法则回退 `<id>.cgp`。 */
  internal fun packageFileName(
    id: String,
    originalName: String?,
  ): String {
    val base =
      (originalName ?: "")
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .trim()
        .let { if (it.endsWith(".cgp", ignoreCase = true)) it.dropLast(4) else it }
    val safe =
      base.takeIf { candidate ->
        candidate.isNotBlank() &&
          candidate.length <= 80 &&
          candidate.all { c -> c.isLetterOrDigit() || c in "._-" }
      } ?: id.takeIf { ID_REGEX.matches(it) } ?: "plugin"
    return "$safe.cgp"
  }

  /** 分支名：带插件 id 与版本，同一插件不同版本各自一条分支，互不覆盖。 */
  internal fun branchName(
    id: String,
    version: String,
  ): String = "$BRANCH_PREFIX/$id-${sanitizeVersion(version)}"

  private fun sanitizeVersion(version: String): String = version.replace(Regex("[^A-Za-z0-9._-]"), "-").take(40)

  internal fun commitMessage(manifest: PluginSubmissionManifest): String =
    "feat(plugins): 投稿 ${manifest.name} ${manifest.version}\n\n" +
      "插件 id：${manifest.id}\n由 AndroidIDE-ACS App 内提交。"

  /** PR 正文：写明自动提交、合并前需人工检查插件内容。 */
  internal fun prBody(manifest: PluginSubmissionManifest): String =
    buildString {
      appendLine("由 AndroidIDE-ACS App 内「插件投稿」自动提交。")
      appendLine()
      appendLine("- 插件 id：`${manifest.id}`")
      appendLine("- 名称：${manifest.name}")
      appendLine("- 版本：${manifest.version}")
      if (manifest.author.isNotBlank()) appendLine("- 作者：${manifest.author}")
      if (manifest.description.isNotBlank()) {
        appendLine()
        appendLine("> ${manifest.description}")
      }
      appendLine()
      appendLine("**合并前请人工检查** `plugins/${manifest.id}/plugin.json` 与对应的 `.cgp`：")
      appendLine("插件在 IDE 进程内运行代码，自动校验只能挡住已知危险模式。合并后 CI 会更新 `index.json` 并上传 Release 资产。")
    }
}
