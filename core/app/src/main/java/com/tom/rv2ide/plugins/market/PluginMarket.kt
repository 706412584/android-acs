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
package com.tom.rv2ide.plugins.market

import android.content.Context
import com.tom.rv2ide.utils.MirrorSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 插件市场：拉目录（`index.json`）并按条目下载 `.cgp`。
 *
 * <p>目录来自 `android-acs-plugins` 仓库（GitHub/Gitee 同名），下载与其它组件一样走
 * [MirrorSources] 的三源顺序（常规版 GitHub → Gitee → 转发站；CN 版 Gitee 优先）。
 * 条目里的 `downloadUrl` 只用于判断来源与展示；官方条目的实际下载地址由
 * [MirrorSources.candidates] 生成，避免在清单里写死某一侧的下载域名。
 *
 * <p>缓存：`filesDir/plugin-market-index.json`，TTL 6 小时；网络失败回退旧缓存。
 * 完整性：HTTPS + 清单里的 SHA-256 与大小；索引本身可被替换是已知残余风险（与模板目录
 * 的签名方案相比，插件市场 v1 先依赖 HTTPS + 维护者审核）。
 */
object PluginMarket {
  private val log = LoggerFactory.getLogger(PluginMarket::class.java)

  const val REPO = "706412584/android-acs-plugins"
  private const val GITEE_OWNER = "wu-yongchengsvip_admin"
  const val BRANCH = "master"
  const val TAG = "plugins-v1"
  private const val PLUGIN_GITHUB_RELEASE =
    "https://github.com/706412584/android-acs-plugins/releases/download"
  private const val INDEX_PATH = "index.json"
  private const val CACHE_FILE = "plugin-market-index.json"
  private const val CACHE_TTL_MS = 6L * 60 * 60 * 1000
  private const val MAX_PACKAGE_BYTES = 200L * 1024 * 1024

  private val client =
    OkHttpClient
      .Builder()
      .connectTimeout(8, TimeUnit.SECONDS)
      .readTimeout(20, TimeUnit.SECONDS)
      .build()

  private fun indexUrls(): List<String> {
    val name = REPO.substringAfterLast('/')
    val gitee = "https://gitee.com/$GITEE_OWNER/$name/raw/$BRANCH/$INDEX_PATH"
    val github = "https://raw.githubusercontent.com/$REPO/$BRANCH/$INDEX_PATH"
    val proxies = listOf("https://gh-proxy.com/$github", "https://ghfast.top/$github")
    return if (MirrorSources.prefersGitee()) {
      listOf(gitee, github) + proxies
    } else {
      listOf(github, gitee) + proxies
    }
  }

  private fun cacheFile(context: Context): File = File(context.filesDir, CACHE_FILE)

  suspend fun loadIndex(
    context: Context,
    force: Boolean = false,
  ): Result<PluginMarketIndex> =
    withContext(Dispatchers.IO) {
      val cached = readCache(context)
      if (!force && cached != null && System.currentTimeMillis() - cached.second < CACHE_TTL_MS) {
        return@withContext Result.success(cached.first)
      }
      val text = fetchIndexText()
      if (text == null) {
        return@withContext if (cached != null) {
          Result.success(cached.first)
        } else {
          Result.failure(IOException("插件市场加载失败：所有镜像通道均不可达，请检查网络"))
        }
      }
      val parsed = runCatching { PluginMarketIndex.parse(text) }
      parsed.fold(
        onSuccess = { index ->
          if (index.schemaVersion > PluginMarketIndex.SUPPORTED_SCHEMA) {
            log.warn(
              "插件市场清单版本 {} 高于本 App 支持的 {}",
              index.schemaVersion,
              PluginMarketIndex.SUPPORTED_SCHEMA,
            )
          }
          runCatching { cacheFile(context).writeText(text) }
          Result.success(index)
        },
        onFailure = { error ->
          log.warn("插件市场清单解析失败", error)
          if (cached != null) {
            Result.success(cached.first)
          } else {
            Result.failure(IOException("插件市场清单格式不对：${error.message}"))
          }
        },
      )
    }

  private suspend fun fetchIndexText(): String? =
    coroutineScope {
      indexUrls().map { url -> async { getText(url) } }.firstNotNullOfOrNull { it.await() }
    }

  private fun getText(url: String): String? =
    runCatching {
      val request =
        Request
          .Builder()
          .url(url)
          .header("User-Agent", "AndroidIDE-ACS")
          .build()
      client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) null else response.body?.string()
      }
    }.getOrNull()

  private fun readCache(context: Context): Pair<PluginMarketIndex, Long>? =
    runCatching {
      val file = cacheFile(context)
      if (!file.isFile) return null
      PluginMarketIndex.parse(file.readText()) to file.lastModified()
    }.getOrNull()

  /**
   * 下载并校验一个插件包到市场缓存目录。
   *
   * @return 校验通过的 `.cgp` 文件；失败时返回可直接展示给用户的原因
   */
  suspend fun downloadPlugin(
    context: Context,
    plugin: MarketPlugin,
    onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
  ): Result<File> =
    withContext(Dispatchers.IO) {
      if (!plugin.supports(
          android.os.Build.SUPPORTED_ABIS
            .toList(),
        )
      ) {
        return@withContext Result.failure(IOException("插件不支持本机 CPU 架构"))
      }
      if (plugin.sizeBytes > MAX_PACKAGE_BYTES) {
        return@withContext Result.failure(IOException("插件包超过大小上限"))
      }
      val dir = File(context.cacheDir, "plugin-market").apply { mkdirs() }
      // 取消后旧下载可能仍在后台阻塞读取（HttpURLConnection 不可中断），临时文件名唯一，
      // 避免与新一次安装争写同一个 .part 文件。
      val tmp = File.createTempFile("${plugin.id}-${plugin.version}-", ".part", dir)
      val dest = File(dir, "${plugin.id}-${plugin.version}.cgp")
      try {
        val urls =
          if (plugin.official) {
            MirrorSources.candidatesForRepo(
              PLUGIN_GITHUB_RELEASE,
              MirrorSources.giteeReleaseBase("android-acs-plugins"),
              TAG,
              plugin.fileName,
            )
          } else {
            sourcesFor(plugin.downloadUrl)
          }
        if (urls.isEmpty()) return@withContext Result.failure(IOException("没有可用的插件下载源"))
        val ok =
          MirrorSources.download(urls, tmp, "[Plugins]", { line -> log.debug(line) }) {
            downloaded,
            total,
            ->
            onProgress(downloaded, if (total > 0) total else plugin.sizeBytes)
          }
        if (!ok) return@withContext Result.failure(IOException("插件下载失败：所有镜像通道均不可达"))
        if (plugin.sizeBytes > 0 && tmp.length() != plugin.sizeBytes) {
          return@withContext Result.failure(
            IOException("插件包大小不一致（期望 ${plugin.sizeBytes}，实际 ${tmp.length()}）"),
          )
        }
        val digest = sha256(tmp)
        if (!digest.equals(plugin.sha256, ignoreCase = true)) {
          return@withContext Result.failure(
            IOException("插件包校验失败：下载内容与市场清单不一致，已丢弃"),
          )
        }
        dest.delete()
        if (!tmp.renameTo(dest)) {
          return@withContext Result.failure(IOException("无法写入 ${dest.absolutePath}"))
        }
        Result.success(dest)
      } finally {
        tmp.delete()
      }
    }

  /** 非官方条目的回退：原地址 + GitHub 转发站；Gitee 地址直连。 */
  private fun sourcesFor(url: String): List<String> =
    when {
      url.startsWith("https://gitee.com/") -> {
        listOf(url)
      }

      url.startsWith("https://gh-proxy.com/") || url.startsWith("https://ghfast.top/") -> {
        listOf(url)
      }

      url.startsWith("https://github.com/") -> {
        listOf(url) + MirrorSources.GITHUB_PROXY_PREFIXES.map { "$it$url" }
      }

      else -> {
        listOf(url)
      }
    }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(128 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  fun clearCache(context: Context) {
    runCatching { File(context.cacheDir, "plugin-market").deleteRecursively() }
  }
}
