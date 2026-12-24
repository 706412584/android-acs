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

/**
 * 插件审核：维护者在 App 内直接处理投稿 PR。
 *
 * <p>审核队列就是上游仓库的开放 PR 列表——投稿端每个 PR 只投一个插件
 * （`plugins/<id>/plugin.json` + `.cgp`），不需要另建投稿系统。
 *
 * <p>**谁能审**：对上游仓库有 push 权限的人。用 GitHub 的 `permissions.push` 判定。
 *
 * <p>**通过** = 合并 PR；合并后 CI（build-index.yml）自动打包上架、更新 index.json。
 * 可选「标为已验证」把插件 id 写进 `.github/verified-plugins.txt`。
 *
 * <p>**拒绝** = 在 PR 上留言说明原因后关闭。
 */
object PluginReview {
  private val log = LoggerFactory.getLogger(PluginReview::class.java)

  private const val UPSTREAM_OWNER = PluginPublisher.UPSTREAM_OWNER
  private const val UPSTREAM_REPO = PluginPublisher.UPSTREAM_REPO

  /** 审核队列里的一条投稿，PR 元信息 + 从 PR 分支读出来的 plugin.json。 */
  data class Submission(
    val pull: GitHubApi.ReviewPull,
    val manifest: PluginSubmissionManifest?,
    /** manifest 读不到时的原因（审核员据此判断是投稿者包坏了还是网络问题） */
    val manifestError: String?,
  )

  data class ReviewOutcome(
    val message: String,
  )

  /** 当前登录的 GitHub 令牌能否审核（对上游仓库有 push 权限）。 */
  suspend fun canReview(context: Context): Boolean =
    withContext(Dispatchers.IO) {
      val token = GitHubTokenStore.token(context)
      if (token == null) {
        log.info("审核资格：未登录 GitHub")
        return@withContext false
      }
      val info = GitHubApi.repoInfo(token, UPSTREAM_OWNER, UPSTREAM_REPO)
      val canPush = info.map { it.canPush }.getOrDefault(false)
      if (!canPush) {
        log.warn(
          "审核资格：无 push 权限（{}）",
          info.exceptionOrNull()?.message ?: "仓库未返回 push=true",
        )
      }
      canPush
    }

  /** 拉审核队列：上游仓库的全部开放 PR，逐条读 PR 上的 plugin.json。 */
  suspend fun queue(context: Context): Result<List<Submission>> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        val pulls = GitHubApi.listPulls(token, UPSTREAM_OWNER, UPSTREAM_REPO).getOrThrow()
        pulls.map { p ->
          val id =
            runCatching {
              GitHubApi
                .prFiles(token, UPSTREAM_OWNER, UPSTREAM_REPO, p.number)
                .getOrThrow()
                .mapNotNull { pathToPluginId(it) }
                .firstOrNull()
            }.getOrNull() ?: pluginIdOf(p.branch)
          val (manifest, reason) =
            if (id == null) {
              null to "认不出这个 PR 改了哪个插件（改动里没有 plugins/<id>/plugin.json）"
            } else {
              readManifest(token, p, id)
            }
          Submission(pull = p, manifest = manifest, manifestError = reason)
        }
      }
    }

  /**
   * 通过：合并 PR；[verify] 时把插件 id 写进已验证名单。
   *
   * <p>合并与打标是两个独立动作：打标失败不回滚合并（插件已经上架，只是徽章稍后补）。
   */
  suspend fun approve(
    context: Context,
    submission: Submission,
    verify: Boolean,
  ): Result<ReviewOutcome> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        val m = submission.manifest ?: error("没有 plugin.json，无法确认插件身份")
        val id = m.id
        if (!PluginPublisher.ID_REGEX.matches(id)) error("插件 id 不合法：$id")

        // 合并前校验 PR 改动范围：审核队列只按 plugin.json 识别插件，网页上开的 PR
        // 可能夹带 tools/ 或 .github/ 改动，不能照单合并进 master。
        val changed =
          GitHubApi.prFiles(token, UPSTREAM_OWNER, UPSTREAM_REPO, submission.pull.number).getOrThrow()
        val unexpected = changed.filterNot { isSubmissionPath(id, it) }
        if (changed.isEmpty() || unexpected.isNotEmpty()) {
          error("PR 含有投稿插件之外的改动，拒绝合并：${unexpected.joinToString(", ")}")
        }
        val cgpCount =
          changed.count { it.startsWith("plugins/$id/") && it.endsWith(".cgp", ignoreCase = true) }
        if (!changed.contains("plugins/$id/plugin.json") || cgpCount != 1) {
          error("PR 改动不符合插件投稿结构（需要 plugins/$id/plugin.json 与恰好一个 .cgp）")
        }
        // manifest 是队列加载时按 head sha 读的快照；合并前确认 PR 头没有变化（防 force-push 换内容）。
        val currentHead =
          GitHubApi.pullHeadSha(token, UPSTREAM_OWNER, UPSTREAM_REPO, submission.pull.number).getOrThrow()
        if (submission.pull.headSha.isNotBlank() && currentHead != submission.pull.headSha) {
          error("PR 在审核期间有更新，请刷新审核队列后重新审核")
        }

        val sha =
          GitHubApi
            .mergePull(
              token,
              UPSTREAM_OWNER,
              UPSTREAM_REPO,
              submission.pull.number,
              commitTitle = "合并投稿：$id ${m.version}（by ${submission.pull.author}）",
            ).getOrThrow()
        log.info("插件 {} 投稿 PR #{} 已合并 {}", id, submission.pull.number, sha)

        var extra = ""
        if (verify) {
          GitHubApi
            .addVerifiedPlugin(
              token,
              UPSTREAM_OWNER,
              UPSTREAM_REPO,
              id,
              message = "verified: $id（审核通过，by AndroidIDE-ACS App）",
            ).onFailure { e ->
              extra = "；但打「已验证」标失败：${e.message}（可稍后在仓库手动补）"
            }
        }
        ReviewOutcome("已合并「${m.name} ${m.version}」，CI 打包上架需要几分钟$extra")
      }
    }

  /** 拒绝：在 PR 上留言（不给原因则用默认文案）后关闭。 */
  suspend fun reject(
    context: Context,
    submission: Submission,
    reason: String?,
  ): Result<ReviewOutcome> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        val why =
          reason?.trim()?.takeUnless { it.isEmpty() }
            ?: "不符合收录要求，暂不合并。欢迎修改后重新提交。"
        GitHubApi
          .commentOnPull(
            token,
            UPSTREAM_OWNER,
            UPSTREAM_REPO,
            submission.pull.number,
            body = "**审核未通过**：$why\n\n修改后欢迎重新提交。",
          ).getOrThrow()
        GitHubApi
          .closePull(token, UPSTREAM_OWNER, UPSTREAM_REPO, submission.pull.number)
          .getOrThrow()
        log.info("插件投稿 PR #{} 已驳回", submission.pull.number)
        ReviewOutcome("已拒绝并通知投稿者")
      }
    }

  // ───────────────────────── 管理：历史与上下架 ─────────────────────────

  /** 已处理（关闭）的投稿，历史列表条目。 */
  data class HistoryItem(
    val pull: GitHubApi.ReviewPull,
    /** merged=true 是通过；否则是被拒 */
    val approved: Boolean,
    /** 插件 id（prFiles 解析不出时为 null，界面只显示标题） */
    val pluginId: String?,
  )

  /** 已关闭的 PR（合并的 + 被拒的），按更新时间倒序。 */
  suspend fun history(context: Context): Result<List<HistoryItem>> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        GitHubApi
          .listPulls(token, UPSTREAM_OWNER, UPSTREAM_REPO, state = "closed")
          .getOrThrow()
          .map { p ->
            val id =
              runCatching {
                GitHubApi
                  .prFiles(token, UPSTREAM_OWNER, UPSTREAM_REPO, p.number)
                  .getOrThrow()
                  .mapNotNull { pathToPluginId(it) }
                  .firstOrNull()
              }.getOrNull() ?: pluginIdOf(p.branch)
            HistoryItem(pull = p, approved = p.mergedAt != null, pluginId = id)
          }
      }
    }

  /**
   * 下架：删 master 的 `plugins/<id>/` 并把 id 移出 verified 名单。
   *
   * <p>CI 会重新生成 index.json——目录没了插件条目就消失，市场同步下架。
   */
  suspend fun takeDown(
    context: Context,
    pluginId: String,
  ): Result<ReviewOutcome> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        if (!PluginPublisher.ID_REGEX.matches(pluginId)) error("插件 id 不合法：$pluginId")
        val removed =
          GitHubApi
            .deleteDirectory(
              token,
              UPSTREAM_OWNER,
              UPSTREAM_REPO,
              "master",
              "plugins/$pluginId",
              message = "chore(plugins): 下架 $pluginId（by AndroidIDE-ACS App）",
            ).getOrThrow()
        if (!removed) error("「$pluginId」本就未上架（仓库里没有它的目录）")
        removeVerifiedPlugin(token, pluginId)
        log.info("插件 {} 已下架", pluginId)
        ReviewOutcome("已下架「$pluginId」，索引更新需要几分钟")
      }
    }

  /** 重新上架：把该插件最后一次投稿的文件从 PR 提交拷回 master。 */
  suspend fun restore(
    context: Context,
    item: HistoryItem,
  ): Result<ReviewOutcome> =
    withContext(Dispatchers.IO) {
      runCatching {
        val token = GitHubTokenStore.token(context) ?: error("请先登录 GitHub")
        val id = item.pluginId ?: error("解析不出插件 id，请到 GitHub 手动处理")
        val files =
          runCatching {
            GitHubApi
              .prFiles(token, UPSTREAM_OWNER, UPSTREAM_REPO, item.pull.number)
              .getOrThrow()
          }.getOrElse { error("读不到原 PR 的文件清单，请重新投稿该插件") }
        val pluginFiles = files.filter { it.startsWith("plugins/$id/") }
        if (pluginFiles.isEmpty()) error("PR #${item.pull.number} 里没有该插件的文件")

        val ref = manifestRef(item.pull) ?: error("PR 没有可读的 ref，请到 GitHub 手动恢复")
        val entries =
          pluginFiles.map { path ->
            val b64 =
              GitHubApi.fileBase64(token, UPSTREAM_OWNER, UPSTREAM_REPO, path, ref)
                ?: error("读不到 PR 提交里的 $path")
            GitHubApi.FileEntry(
              path,
              java.util.Base64
                .getDecoder()
                .decode(b64),
            )
          }
        GitHubApi
          .commitFiles(
            token = token,
            login = UPSTREAM_OWNER,
            repo = UPSTREAM_REPO,
            base = "master",
            branch = "master",
            files = entries,
            message = "chore(plugins): 恢复 $id（by AndroidIDE-ACS App，源自 PR #${item.pull.number}）",
            forcePush = false,
          ).getOrThrow()
        log.info("插件 {} 已恢复上架", id)
        ReviewOutcome("已恢复「$id」，索引更新需要几分钟")
      }
    }

  /** 从 verified 名单移除一个 id（下架配套；文件不存在或没有该 id 都静默成功）。 */
  private suspend fun removeVerifiedPlugin(
    token: String,
    pluginId: String,
  ) {
    runCatching {
      val path = ".github/verified-plugins.txt"
      val existing = runCatching { call(token, path) }.getOrNull() ?: return
      val currentSha = existing.first
      val currentText = existing.second
      val kept =
        currentText
          .lineSequence()
          .filterNot { it.trim().lowercase() == pluginId.lowercase() }
          .joinToString("\n")
      if (kept == currentText) return
      val body =
        JSONObject()
          .put("message", "unverified: $pluginId（下架，by App）")
          .put(
            "content",
            java.util.Base64
              .getEncoder()
              .encodeToString((kept + "\n").toByteArray(Charsets.UTF_8)),
          ).put("sha", currentSha)
      GitHubApi.putFile(token, UPSTREAM_OWNER, UPSTREAM_REPO, path, body.toString())
    }
  }

  /** 读文件（文本 + sha），contents GET 的通用封装（removeVerifiedPlugin 用）。 */
  private suspend fun call(
    token: String,
    path: String,
  ): Pair<String, String>? {
    val res =
      runCatching { GitHubApi.getFile(token, UPSTREAM_OWNER, UPSTREAM_REPO, path) }
        .getOrNull() ?: return null
    val o = JSONObject(res)
    val sha = o.optString("sha")
    val b64 = o.optString("content").replace("\n", "").replace("\r", "")
    if (b64.isBlank()) return null
    val text =
      String(
        java.util.Base64
          .getDecoder()
          .decode(b64),
        Charsets.UTF_8,
      )
    return sha to text
  }

  /** 读某个 PR 里 `plugins/<id>/plugin.json` 并解析。 */
  private suspend fun readManifest(
    token: String,
    pull: GitHubApi.ReviewPull,
    id: String,
  ): Pair<PluginSubmissionManifest?, String?> {
    val path = "plugins/$id/plugin.json"
    val ref = manifestRef(pull) ?: return null to "PR 没有可读的 ref，请到 GitHub 上看"
    val text =
      runCatching { GitHubApi.prFileText(token, UPSTREAM_OWNER, UPSTREAM_REPO, ref, path) }
        .getOrNull() ?: return null to "读不到 $path（PR 里没有这个文件）"
    return PluginSubmissionManifest.parse(text).fold(
      onSuccess = { it to null },
      onFailure = { null to "plugin.json 解析失败：${it.message}" },
    )
  }

  /**
   * 读 PR 文件用的 ref。
   *
   * <p>优先 head sha：投稿分支只在投稿者的 fork 里，上游仓库解析不到分支名；
   * PR 的头提交一定已在上游对象库。
   */
  internal fun manifestRef(pull: GitHubApi.ReviewPull): String? = pull.headSha.takeIf { it.isNotBlank() } ?: pull.branch.takeIf { it.isNotBlank() }

  /**
   * 从 PR 分支名解析插件 id（兜底路径）。分支名是 `submission/<id>-<version>`，
   * id 与版本都可能含 `-`，名字上切不开——先按 `-` 逐段回退找最长合法 id。
   */
  internal fun pluginIdOf(branch: String): String? {
    val prefix = PluginPublisher.BRANCH_PREFIX + "/"
    if (!branch.startsWith(prefix)) return null
    val rest = branch.removePrefix(prefix)
    // 分支名是 <id>-<version>：从右往左找第一个能拆成「合法 id + 合法 version」的 '-'。
    var index = rest.length
    while (true) {
      index = rest.lastIndexOf('-', index - 1)
      if (index <= 0) break
      val id = rest.substring(0, index)
      val version = rest.substring(index + 1)
      if (PluginPublisher.ID_REGEX.matches(id) && PluginPublisher.VERSION_REGEX.matches(version)) {
        return id
      }
    }
    var candidate = rest
    while (true) {
      if (PluginPublisher.ID_REGEX.matches(candidate)) return candidate
      if (!candidate.contains('-')) return null
      candidate = candidate.substringBeforeLast('-')
    }
  }

  /** PR 改动路径 → 插件 id。 */
  internal fun pathToPluginId(path: String): String? {
    val m = PLUGIN_PATH_REGEX.find(path) ?: return null
    return m.groupValues[1].takeIf { PluginPublisher.ID_REGEX.matches(it) }
  }

  /** PR 允许改动的路径：`plugins/<id>/plugin.json` 或 `plugins/<id>/<name>.cgp`（单层文件）。 */
  internal fun isSubmissionPath(
    id: String,
    path: String,
  ): Boolean {
    if (!PluginPublisher.ID_REGEX.matches(id)) return false
    if (path == "plugins/$id/plugin.json") return true
    val prefix = "plugins/$id/"
    if (!path.startsWith(prefix)) return false
    val name = path.removePrefix(prefix)
    return name.isNotEmpty() && !name.contains('/') && name.endsWith(".cgp", ignoreCase = true)
  }

  private val PLUGIN_PATH_REGEX = Regex("^plugins/([^/]+)/plugin\\.json$")

  /** 市场已发布的版本；审核时给「这个投稿是不是降级/重复」提供参照。 */
  suspend fun publishedVersion(
    context: Context,
    pluginId: String,
  ): String? = PluginPublisher.publishedVersion(context, pluginId)

  /** 投稿版本是否比已发布的新（false = 重复投稿/降级，审核员可直接拒）。 */
  fun isNewerThanPublished(
    manifest: PluginSubmissionManifest,
    published: String?,
  ): Boolean =
    published == null ||
      com.tom.rv2ide.plugins.market
        .isNewerVersion(manifest.version, published)
}
