package com.tom.rv2ide.plugins.publish

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

/**
 * GitHub REST API 中发布插件用到的那些端点。
 *
 * 约定与项目其它网络组件一致：**发送层 private，URL / body 构造与响应解析提成 internal
 * 纯函数**（`PluginMarket.indexUrls()`、`CloudflareApi.describeError()` 同款），
 * 这样能在没有 mockwebserver 的前提下把协议细节测住。
 *
 * 几个真机上会踩的点都写在对应函数上：GitHub 缺 `User-Agent` 会 403；
 * **权限不足返 404 而非 403**；`POST /forks` 对已存在的 fork 返 200 而不是 202。
 */
object GitHubApi {
  private val log = LoggerFactory.getLogger(GitHubApi::class.java)

  const val API = "https://api.github.com"

  private val JSON = "application/json; charset=utf-8".toMediaType()

  private val client: OkHttpClient by lazy {
    OkHttpClient
      .Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .writeTimeout(60, TimeUnit.SECONDS)
      .build()
  }

  data class RepoInfo(
    val defaultBranch: String,
    /** 当前令牌能否 push（审核员判定依据）；匿名/无权限时为 false。 */
    val canPush: Boolean = false,
  )

  data class ForkInfo(
    val login: String,
    val defaultBranch: String,
  )

  /** 要提交进仓库的一个文件：仓库内相对路径 → 内容 */
  data class FileEntry(
    val path: String,
    val content: ByteArray,
  ) {
    // ByteArray 的 equals/hashCode 是引用比较，data class 自动生成的实现会误导
    override fun equals(other: Any?): Boolean = other is FileEntry && path == other.path && content.contentEquals(other.content)

    override fun hashCode(): Int = 31 * path.hashCode() + content.contentHashCode()
  }

  // ───────────────────────── 发送层（private） ─────────────────────────

  private enum class Method { GET, POST, PATCH, PUT, DELETE }

  /**
   * 发一个请求并返回正文。
   *
   * [token] 只在这一层出现：不写日志、不进异常消息（GitHub 的响应体里也没有它）。
   */
  private suspend fun call(
    token: String,
    method: Method,
    path: String,
    body: String? = null,
    allowCodes: Set<Int> = setOf(200, 201),
  ): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        val builder =
          Request
            .Builder()
            .url(url(path))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            // GitHub 要求带 UA，缺了会被拒
            .header("User-Agent", "AndroidIDE-ACS")
        val rb = body?.toRequestBody(JSON)
        when (method) {
          Method.GET -> builder.get()
          Method.POST -> builder.post(rb ?: "".toRequestBody(JSON))
          Method.PATCH -> builder.patch(rb ?: "".toRequestBody(JSON))
          Method.PUT -> builder.put(rb ?: "".toRequestBody(JSON))
          Method.DELETE -> builder.delete(rb ?: "".toRequestBody(JSON))
        }
        client.newCall(builder.build()).execute().use { resp ->
          val text = resp.body?.string().orEmpty()
          if (resp.code !in allowCodes) error(errorMessage(resp.code, text))
          text
        }
      }
    }

  // ───────────────────────── 公开操作 ─────────────────────────

  /** 校验令牌并拿用户名。 */
  suspend fun whoAmI(token: String): Result<String> =
    call(token, Method.GET, "/user")
      .mapCatching { JSONObject(it).optString("login") }
      .mapCatching { it.ifBlank { error("无法从 /user 读取出用户名") } }

  suspend fun repoInfo(
    token: String,
    owner: String,
    repo: String,
  ): Result<RepoInfo> =
    call(token, Method.GET, "/repos/$owner/$repo").mapCatching {
      val o = JSONObject(it)
      RepoInfo(
        defaultBranch = o.optString("default_branch", "master"),
        // permissions 只在带令牌请求时出现；匿名响应里没有这个对象
        canPush = o.optJSONObject("permissions")?.optBoolean("push", false) ?: false,
      )
    }

  /**
   * 确保存在 fork。
   *
   * 已 fork 过时 GitHub 返回 **200**（不是 202），两者都要当成功。
   */
  suspend fun ensureFork(
    token: String,
    owner: String,
    repo: String,
  ): Result<ForkInfo> =
    call(token, Method.POST, "/repos/$owner/$repo/forks", body = "{}", allowCodes = setOf(200, 201, 202))
      .mapCatching {
        val o = JSONObject(it)
        ForkInfo(
          login = o.optJSONObject("owner")?.optString("login").orEmpty(),
          defaultBranch = o.optString("default_branch", "master"),
        )
      }

  /**
   * 等 fork 就绪。
   *
   * fork 是异步的：`POST /forks` 返回后立刻去读它的 ref 可能 404。
   * 判断依据用「GET 该仓库能拿到 200」。
   */
  suspend fun awaitForkReady(
    token: String,
    login: String,
    repo: String,
    attempts: Int = 10,
    delayMs: Long = 2000,
  ): Boolean =
    withContext(Dispatchers.IO) {
      repeat(attempts) { i ->
        if (call(token, Method.GET, "/repos/$login/$repo").isSuccess) return@withContext true
        if (i < attempts - 1) delay(delayMs)
      }
      false
    }

  /**
   * 让 fork 跟上上游（best-effort）。
   *
   * 不做也能出 PR：GitHub 的 PR diff 按 merge base 计算，落后的 fork 不会把
   * 上游的新提交显示成本次改动。所以这里失败只记日志、不阻断。
   */
  suspend fun syncFork(
    token: String,
    login: String,
    repo: String,
    branch: String,
  ) {
    runCatching {
      call(
        token,
        Method.POST,
        "/repos/$login/$repo/merge-upstream",
        body = JSONObject().put("branch", branch).toString(),
        allowCodes = setOf(200, 409), // 409 = 已是最新
      )
    }.onFailure {
      log.warn("fork 同步上游失败（不影响提交）：{}", it.message)
    }
  }

  /**
   * 把若干文件提交成**一个** commit，并把 [branch] 指向它。
   *
   * 用 Git Data API（blob → tree → commit → ref）而不是逐文件 `PUT /contents`：
   * 后者每个文件产生一个 commit，PR 会变成十几条「Create xxx」的噪声。
   *
   * **tree 必须带 `base_tree`**：不带就是把整棵树替换掉，
   * 仓库里的 `index.json`、`tools/` 等会全部消失。
   *
   * @param forcePush 更新已有分支时是否强制覆盖。投稿走自己的分支可以覆盖（true）；
   *        **直接改 master 必须传 false**，否则并发提交会被静默覆盖。
   * @return 新 commit 的 sha
   */
  suspend fun commitFiles(
    token: String,
    login: String,
    repo: String,
    base: String,
    branch: String,
    files: List<FileEntry>,
    message: String,
    forcePush: Boolean = true,
    deletedPaths: List<String> = emptyList(),
  ): Result<String> =
    withContext(Dispatchers.IO) {
      runCatching {
        val baseSha = commitShaAt(token, login, repo, base)
        val baseTree = treeShaOf(token, login, repo, baseSha)

        val blobs =
          files.map { entry ->
            val res =
              call(
                token,
                Method.POST,
                "/repos/$login/$repo/git/blobs",
                body = blobBody(toBase64(entry.content)),
              ).getOrThrow()
            treeEntry(
              path = entry.path,
              mode = "100644",
              type = "blob",
              sha = JSONObject(res).optString("sha"),
            )
          }
        val removed = deletedPaths.map { deletionEntry(it) }

        val treeRes =
          call(
            token,
            Method.POST,
            "/repos/$login/$repo/git/trees",
            body = treeBody(baseTree, blobs + removed),
            allowCodes = setOf(201, 200),
          ).getOrThrow()
        val treeSha = JSONObject(treeRes).optString("sha")

        val commitRes =
          call(
            token,
            Method.POST,
            "/repos/$login/$repo/git/commits",
            body = commitBody(message, treeSha, baseSha),
            allowCodes = setOf(201, 200),
          ).getOrThrow()
        val commitSha = JSONObject(commitRes).optString("sha")

        // 新分支要 POST，已存在的分支要 PATCH —— 不能一律 PATCH
        val exists =
          call(token, Method.GET, "/repos/$login/$repo/git/ref/heads/$branch")
            .isSuccess
        val path =
          if (exists) {
            "/repos/$login/$repo/git/refs/heads/$branch"
          } else {
            "/repos/$login/$repo/git/refs"
          }
        call(
          token,
          if (exists) Method.PATCH else Method.POST,
          path,
          body = refBody(if (exists) commitSha else "refs/heads/$branch", commitSha, force = exists && forcePush),
          allowCodes = setOf(200, 201),
        ).getOrThrow()

        commitSha
      }
    }

  private suspend fun commitShaAt(
    token: String,
    login: String,
    repo: String,
    branch: String,
  ): String {
    val res = call(token, Method.GET, "/repos/$login/$repo/git/ref/heads/$branch").getOrThrow()
    return JSONObject(res).optJSONObject("object")?.optString("sha").orEmpty().ifBlank {
      error("读不出 $branch 的 commit sha")
    }
  }

  private suspend fun treeShaOf(
    token: String,
    login: String,
    repo: String,
    commitSha: String,
  ): String {
    val res = call(token, Method.GET, "/repos/$login/$repo/git/commits/$commitSha").getOrThrow()
    return JSONObject(res).optJSONObject("tree")?.optString("sha").orEmpty().ifBlank {
      error("读不出 commit $commitSha 的 tree")
    }
  }

  /**
   * 上游仓库里某个文件的文本内容；不存在（或没权限）返回 null。
   *
   * 用来查「这个 id 已发布的版本」。404 在这里是正常情况（首次发布），
   * 所以不能当错误抛。
   */
  suspend fun fileText(
    token: String,
    owner: String,
    repo: String,
    path: String,
    ref: String,
  ): String? =
    withContext(Dispatchers.IO) {
      runCatching {
        val res =
          call(
            token,
            Method.GET,
            "/repos/$owner/$repo/contents/$path?ref=$ref",
            allowCodes = setOf(200),
          ).getOrThrow()
        val o = JSONObject(res)
        val b64 = o.optString("content").replace("\n", "").replace("\r", "")
        // 用 java.util.Base64 而非 android.util.Base64：后者在 JVM 单测里是 stub
        if (b64.isBlank()) {
          null
        } else {
          String(
            java.util.Base64
              .getDecoder()
              .decode(b64),
            Charsets.UTF_8,
          )
        }
      }.getOrNull()
    }

  /** 找已存在的 PR（**必须带 `state=all`**，否则已关闭的查不到会重复开）。 */
  suspend fun findPull(
    token: String,
    owner: String,
    repo: String,
    head: String,
  ): Result<String?> =
    call(token, Method.GET, "/repos/$owner/$repo/pulls?${pullsQuery(head)}")
      .mapCatching { body ->
        val arr = JSONArray(body)
        if (arr.length() == 0) {
          null
        } else {
          arr.optJSONObject(0)?.optString("html_url")?.takeIf { it.isNotBlank() }
        }
      }

  suspend fun createPull(
    token: String,
    owner: String,
    repo: String,
    title: String,
    head: String,
    base: String,
    body: String,
  ): Result<String> =
    call(
      token,
      Method.POST,
      "/repos/$owner/$repo/pulls",
      body = pullBody(title, head, base, body),
      allowCodes = setOf(201, 200),
    ).mapCatching { JSONObject(it).optString("html_url") }

  /** 单 PR 详情里的当前 head 提交 sha（合并前确认审核期间未被 force-push 更新）。 */
  suspend fun pullHeadSha(
    token: String,
    owner: String,
    repo: String,
    number: Long,
  ): Result<String> =
    call(token, Method.GET, "/repos/$owner/$repo/pulls/$number").mapCatching {
      JSONObject(it).optJSONObject("head")?.optString("sha").orEmpty().ifBlank {
        error("读不出 PR #$number 的 head sha")
      }
    }

  /** 按分支名找已存在的 PR（先关后开的场景要用到 head 的 `user:branch` 形式）。 */
  fun headRef(
    login: String,
    branch: String,
  ): String = "$login:$branch"

  // ───────────────────────── 审核（维护者侧） ─────────────────────────

  /** 审核队列里的一条投稿 PR。 */
  data class ReviewPull(
    val number: Long,
    val title: String,
    val branch: String,
    val author: String,
    val htmlUrl: String,
    /**
     * PR 头提交 sha。分支被删（合并后自动删/投稿者清理）后分支名读不到文件，
     * 但 sha 仍在，contents API 可以按 sha 取内容——恢复上架靠它。
     */
    val headSha: String = "",
    /** open/closed；closed 且 mergedAt 非空才是「已合并」 */
    val state: String = "open",
    /**
     * 合并时间（未合并为 null）。
     *
     * **不能用列表接口的 `merged` 字段**：`GET /pulls` 不返回它（只有单个 PR
     * 的详情接口才有），取出来恒为 false，会把所有已合并 PR 显示成「已拒绝」。
     * `merged_at` 在列表接口里是有的。
     */
    val mergedAt: String? = null,
    /** ISO8601；历史列表排序展示用 */
    val updatedAt: String = "",
  )

  /**
   * 仓库的 PR 列表。[state] 取 `open` / `closed` / `all`；
   * 审核队列用 open，已处理历史用 closed（含合并与拒绝）。
   */
  suspend fun listPulls(
    token: String,
    owner: String,
    repo: String,
    state: String = "open",
  ): Result<List<ReviewPull>> =
    call(token, Method.GET, "/repos/$owner/$repo/pulls?state=$state&per_page=50&sort=updated&direction=desc")
      .mapCatching { body -> parsePulls(body) }

  /**
   * 解析 PR 列表响应。**判「已合并」只看 `merged_at`**：列表接口不返回
   * `merged` 布尔（那是单 PR 详情接口才有的字段），用它会把已合并的全判成未合并。
   */
  internal fun parsePulls(body: String): List<ReviewPull> {
    val arr = JSONArray(body)
    return (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      ReviewPull(
        number = o.optLong("number"),
        title = o.optString("title"),
        branch = o.optJSONObject("head")?.optString("ref").orEmpty(),
        author = o.optJSONObject("user")?.optString("login").orEmpty(),
        htmlUrl = o.optString("html_url"),
        headSha = o.optJSONObject("head")?.optString("sha").orEmpty(),
        state = o.optString("state", "open"),
        mergedAt = o.optString("merged_at").takeIf { it.isNotBlank() && it != "null" },
        updatedAt = o.optString("updated_at"),
      )
    }
  }

  /**
   * 某个 ref 上文件的文本；不存在返回 null。
   *
   * [ref] 建议传 PR 的 head sha：投稿分支通常只在**投稿者的 fork** 里，拿分支名到
   * 上游仓库查会 404（见 [PluginReview.queue]）。
   */
  suspend fun prFileText(
    token: String,
    owner: String,
    repo: String,
    ref: String,
    path: String,
  ): String? = fileText(token, owner, repo, path, ref)

  /** 某个 ref 上文件的 base64 原文（二进制安全；不存在返回 null）。 */
  suspend fun fileBase64(
    token: String,
    owner: String,
    repo: String,
    path: String,
    ref: String,
  ): String? =
    withContext(Dispatchers.IO) {
      runCatching {
        val res =
          call(
            token,
            Method.GET,
            "/repos/$owner/$repo/contents/$path?ref=$ref",
            allowCodes = setOf(200),
          ).getOrThrow()
        JSONObject(res)
          .optString("content")
          .replace("\n", "")
          .replace("\r", "")
          .takeIf { it.isNotBlank() }
      }.getOrNull()
    }

  /** PR 改动的文件路径列表（审核队列靠它确定插件 id，分支名解析只是兜底）。 */
  suspend fun prFiles(
    token: String,
    owner: String,
    repo: String,
    number: Long,
  ): Result<List<String>> =
    call(token, Method.GET, "/repos/$owner/$repo/pulls/$number/files?per_page=100")
      .mapCatching { body ->
        val arr = JSONArray(body)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("filename") }
      }

  /** 合并 PR。GitHub 返回 405 的常见原因是分支落后或已有冲突，文案里提示先更新。 */
  suspend fun mergePull(
    token: String,
    owner: String,
    repo: String,
    number: Long,
    commitTitle: String,
  ): Result<String> =
    call(
      token,
      Method.PUT,
      "/repos/$owner/$repo/pulls/$number/merge",
      body = JSONObject().put("merge_method", "merge").put("commit_title", commitTitle).toString(),
      allowCodes = setOf(200),
    ).mapCatching { JSONObject(it).optString("sha") }

  /** 在 PR 上留评论（拒绝原因、审核意见都走这个；PR 的评论就是 issue comment）。 */
  suspend fun commentOnPull(
    token: String,
    owner: String,
    repo: String,
    number: Long,
    body: String,
  ): Result<Unit> =
    call(
      token,
      Method.POST,
      "/repos/$owner/$repo/issues/$number/comments",
      body = JSONObject().put("body", body).toString(),
    ).map { }

  /** 关闭 PR（拒绝动作的最后一步；评论要在关闭**之前**发，关了也能发但没有「驳回」观感）。 */
  suspend fun closePull(
    token: String,
    owner: String,
    repo: String,
    number: Long,
  ): Result<Unit> =
    call(
      token,
      Method.PATCH,
      "/repos/$owner/$repo/pulls/$number",
      body = JSONObject().put("state", "closed").toString(),
      allowCodes = setOf(200),
    ).map { }

  /**
   * 把插件 id 写进 `.github/verified-plugins.txt`（维护者签发「已验证」的唯一方式）。
   *
   * 直接改 master：审核员刚合并了该插件的 PR，紧接着追加一行是正常的管理动作；
   * 这次 push 会再触发一次 CI，把 trust 从 community 改成 verified。
   * 文件不存在（首次）时创建，带说明头注释；已签过则幂等返回。
   */
  suspend fun addVerifiedPlugin(
    token: String,
    owner: String,
    repo: String,
    pluginId: String,
    message: String,
  ): Result<Unit> =
    withContext(Dispatchers.IO) {
      runCatching {
        val path = ".github/verified-plugins.txt"

        // 一次 contents 请求同时拿正文与 sha（fileText 不返回 sha，这里要 PUT 得有它）
        val existing =
          runCatching {
            call(token, Method.GET, "/repos/$owner/$repo/contents/$path?ref=master").getOrThrow()
          }.getOrNull()
        val currentSha = existing?.let { JSONObject(it).optString("sha") }
        val currentText =
          existing?.let { o ->
            val b64 = JSONObject(o).optString("content").replace("\n", "").replace("\r", "")
            if (b64.isBlank()) {
              ""
            } else {
              String(
                java.util.Base64
                  .getDecoder()
                  .decode(b64),
                Charsets.UTF_8,
              )
            }
          }

        if (currentText != null &&
          currentText
            .lineSequence()
            .map { it.trim().lowercase() }
            .contains(pluginId.lowercase())
        ) {
          return@runCatching // 已签过，幂等
        }
        val header =
          "# 维护者人工确认过的插件（插件 id，小写，一行一个）。\n" +
            "# 由 App 内审核页维护；加入即视为维护者看过插件内容。\n"
        val bodyLines =
          currentText
            ?.lineSequence()
            ?.filterNot { it.startsWith("#") }
            ?.filter { it.isNotBlank() }
            ?.joinToString("\n")
            .orEmpty()
        val updated =
          header +
            (if (bodyLines.isBlank()) "" else "$bodyLines\n") +
            pluginId.lowercase() + "\n"

        val body =
          JSONObject()
            .put("message", message)
            .put("content", toBase64(updated.toByteArray(Charsets.UTF_8)))
        if (currentSha != null) body.put("sha", currentSha)
        call(token, Method.PUT, "/repos/$owner/$repo/contents/$path", body = body.toString())
      }.map { }
    }

  /** 列出仓库某目录在 [ref] 上的直接文件名（不是目录/不存在返回空）。 */
  suspend fun dirFileNames(
    token: String,
    owner: String,
    repo: String,
    path: String,
    ref: String,
  ): Result<List<String>> =
    call(token, Method.GET, "/repos/$owner/$repo/contents/$path?ref=$ref", allowCodes = setOf(200))
      .mapCatching { parseDirFileNames(it) }

  /** 解析 contents API 的目录列表响应，仅返回文件条目名。 */
  internal fun parseDirFileNames(body: String): List<String> {
    val arr = runCatching { JSONArray(body) }.getOrNull() ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      if (o.optString("type") == "file") o.optString("name").takeIf { it.isNotBlank() } else null
    }
  }

  /** 读 contents API 的原始 JSON（调用方自己取 sha/content）。文件不存在抛异常。 */
  suspend fun getFile(
    token: String,
    owner: String,
    repo: String,
    path: String,
  ): String =
    call(token, Method.GET, "/repos/$owner/$repo/contents/$path?ref=master", allowCodes = setOf(200))
      .getOrThrow()

  /** 写 contents API（新建或更新；更新时 body 里要带 sha）。 */
  suspend fun putFile(
    token: String,
    owner: String,
    repo: String,
    path: String,
    body: String,
  ): Result<String> = call(token, Method.PUT, "/repos/$owner/$repo/contents/$path", body = body)

  /** tree 条目：路径、类型（blob/tree）、sha、mode。 */
  data class TreeEntry(
    val path: String,
    val type: String,
    val sha: String,
    val mode: String,
  )

  /** 读一个 tree 的直接子条目（非递归）。 */
  private suspend fun treeEntries(
    token: String,
    owner: String,
    repo: String,
    treeSha: String,
  ): List<TreeEntry> {
    val res = call(token, Method.GET, "/repos/$owner/$repo/git/trees/$treeSha").getOrThrow()
    val arr = JSONObject(res).optJSONArray("tree") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      TreeEntry(
        path = o.optString("path"),
        type = o.optString("type"),
        sha = o.optString("sha"),
        mode = o.optString("mode"),
      )
    }
  }

  /**
   * 删除 master 上的一个目录（下架插件用：删 `plugins/<id>/` 整个目录）。
   *
   * **只用 Contents API，不碰 Git Data API**：App 的 OAuth scope 是
   * `public_repo`，它不含 `git/trees`、`git/ref`、`git/commits` 的权限
   * （那些需要完整的 `repo` scope），调了会得到 404——真机踩到过。
   * Contents API 在 `public_repo` 下可用：`GET /contents/<dir>` 列目录、
   * `DELETE /contents/<file>` 删文件。
   *
   * 递归策略：列出目录条目，tree 类型就继续往里列（最多 [maxDepth] 层，
   * 防止异常结构把请求数撑爆）。删完**回读校验**目录真的不在。
   *
   * 目录不存在（已下架/从未上架）返回 false。
   */
  suspend fun deleteDirectory(
    token: String,
    owner: String,
    repo: String,
    branch: String,
    dir: String,
    message: String,
    maxDepth: Int = 6,
  ): Result<Boolean> =
    withContext(Dispatchers.IO) {
      runCatching {
        val root = dir.trim('/')
        if (root.isEmpty()) error("目录路径为空")

        val files =
          collectFilesByContents(token, owner, repo, branch, root, 0, maxDepth)
            ?: return@runCatching false // 目录不存在
        if (files.isEmpty()) return@runCatching false

        // 深路径优先：先删子文件再删父文件，避免中途目录状态变化影响列举结果
        files.sortedByDescending { it.length }.forEach { path ->
          val info =
            call(
              token,
              Method.GET,
              "/repos/$owner/$repo/contents/$path?ref=$branch",
              allowCodes = setOf(200),
            ).getOrThrow()
          val sha = JSONObject(info).optString("sha")
          call(
            token,
            Method.DELETE,
            "/repos/$owner/$repo/contents/$path",
            body = JSONObject().put("message", message).put("sha", sha).toString(),
            allowCodes = setOf(200),
          ).getOrThrow()
        }

        // 回读校验：目录必须真的不在了
        collectFilesByContents(token, owner, repo, branch, root, 0, maxDepth) == null
      }
    }

  /**
   * 用 Contents API 递归列出目录下的全部文件路径。
   *
   * 目录不存在返回 null（区别于「空目录」的 emptyList——GitHub 不跟踪空目录，
   * 所以实际上空目录也会是 null，两种情况都该当成「没有可删的东西」）。
   */
  private suspend fun collectFilesByContents(
    token: String,
    owner: String,
    repo: String,
    branch: String,
    path: String,
    depth: Int,
    maxDepth: Int,
  ): List<String>? {
    val res =
      runCatching {
        call(
          token,
          Method.GET,
          "/repos/$owner/$repo/contents/$path?ref=$branch",
          allowCodes = setOf(200),
        ).getOrThrow()
      }.getOrNull() ?: return null

    val arr = runCatching { JSONArray(res) }.getOrNull() ?: return null // 单文件而非目录
    val out = mutableListOf<String>()
    for (i in 0 until arr.length()) {
      val e = arr.optJSONObject(i) ?: continue
      val p = e.optString("path")
      when (e.optString("type")) {
        "file" -> {
          out += p
        }

        "dir" -> {
          if (depth < maxDepth) {
            collectFilesByContents(token, owner, repo, branch, p, depth + 1, maxDepth)
              ?.let { out += it }
          }
        }
      }
    }
    return out
  }

  // ───────────────────────── 纯函数（可单测） ─────────────────────────

  internal fun url(path: String): String = API + path

  /** 查询已有 PR 的参数。`state=all` 不能省——默认只返回 open 的。 */
  internal fun pullsQuery(head: String): String = "state=all&head=${encode(head)}&per_page=1"

  internal fun blobBody(base64: String): String = JSONObject().put("content", base64).put("encoding", "base64").toString()

  internal fun treeEntry(
    path: String,
    mode: String,
    type: String,
    sha: String,
  ): JSONObject =
    JSONObject()
      .put("path", path)
      .put("mode", mode)
      .put("type", type)
      .put("sha", sha)

  /** Git tree 删除条目：`sha: null` 表示从 base_tree 删除该路径。 */
  internal fun deletionEntry(path: String): JSONObject =
    JSONObject()
      .put("path", path)
      .put("mode", "100644")
      .put("type", "blob")
      .put("sha", JSONObject.NULL)

  /**
   * 建 tree 的请求体。
   *
   * [baseTree] 非空时必须带上：不带就是把整棵树换成只有这几个文件的新树，
   * 仓库其余内容会在这一次提交里被删掉。
   */
  internal fun treeBody(
    baseTree: String?,
    entries: List<JSONObject>,
  ): String {
    val arr = JSONArray()
    entries.forEach { arr.put(it) }
    val o = JSONObject().put("tree", arr)
    if (!baseTree.isNullOrBlank()) o.put("base_tree", baseTree)
    return o.toString()
  }

  internal fun commitBody(
    message: String,
    treeSha: String,
    parentSha: String,
  ): String =
    JSONObject()
      .put("message", message)
      .put("tree", treeSha)
      .put("parents", JSONArray().put(parentSha))
      .toString()

  /**
   * 建/更新分支引用的请求体。
   *
   * [force] 只在**更新已有分支**时为 true：重复提交同一个插件时要覆盖旧分支。
   * 绝不用「先删分支再建」——删分支会让已存在的 PR 被自动关闭。
   */
  internal fun refBody(
    ref: String,
    sha: String,
    force: Boolean,
  ): String =
    JSONObject()
      .put("ref", ref)
      .put("sha", sha)
      .put("force", force)
      .toString()

  internal fun pullBody(
    title: String,
    head: String,
    base: String,
    body: String,
  ): String =
    JSONObject()
      .put("title", title)
      .put("head", head)
      .put("base", base)
      .put("body", body)
      .toString()

  /**
   * 把非 2xx 响应翻成用户能看懂的原因。
   *
   * **404 是最容易被误解的一个**：GitHub 在「令牌没有该仓库权限」时也返回 404，
   * 所以文案不能写「仓库不存在」——那会把用户引到错误的方向（去检查仓库名，
   * 而实际要检查的是令牌权限与仓库范围）。
   */
  internal fun errorMessage(
    code: Int,
    body: String,
  ): String {
    val detail =
      runCatching {
        val o = JSONObject(body)
        buildString {
          append(o.optString("message"))
          val errors = o.optJSONArray("errors")
          if (errors != null && errors.length() > 0) {
            append("：")
            append(
              (0 until errors.length()).joinToString("；") { i ->
                errors.optJSONObject(i)?.optString("message")
                  ?: errors.optString(i)
              },
            )
          }
        }.trim()
      }.getOrNull().orEmpty()

    return when (code) {
      401 -> {
        "令牌无效或已过期，请重新登录 GitHub"
      }

      403 -> {
        if (detail.contains("rate limit", true)) {
          "请求过于频繁（GitHub 限流），请稍后重试"
        } else {
          "没有权限执行此操作${detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()}"
        }
      }

      404 -> {
        "找不到仓库或文件。可能是令牌缺少 public_repo 权限，或该仓库不在令牌的授权范围内" +
          detail.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
      }

      409 -> {
        "仓库状态冲突，请稍后重试"
      }

      422 -> {
        "提交被 GitHub 拒绝${detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()}"
      }

      else -> {
        "请求失败（HTTP $code）${detail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()}"
      }
    }
  }

  /** 用标准 Base64（带换行）——不能用 android.util.Base64 的 NO_WRAP 之外的变体。 */
  private fun toBase64(bytes: ByteArray): String =
    java.util.Base64
      .getEncoder()
      .encodeToString(bytes)

  private fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
