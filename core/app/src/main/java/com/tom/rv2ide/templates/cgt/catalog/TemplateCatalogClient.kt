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

package com.tom.rv2ide.templates.cgt.catalog

import com.blankj.utilcode.util.AppUtils
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import org.slf4j.LoggerFactory

/**
 * 远程模板目录客户端（06 阶段 3）。
 *
 * <p>渠道顺序完全交给 [MirrorSources]：常规版 GitHub 直连 → 转发站 → Gitee；CN 版 Gitee
 * 优先（`MirrorSources.setCnMirror` 在 `IDEApplication.onCreate` 注入）。不新写 HTTP 循环。
 *
 * <p>目录缓存：`TEMPLATES_CACHE_DIR/catalog.json`（原子替换）。网络失败时回退到缓存并标记
 * [TemplateCatalog.fromCache]（离线模式）；缓存在 `cacheTtlMs` 内且不强制刷新时直接用缓存。
 *
 * <p>下载模板：`TEMPLATES_STAGING_DIR` 临时文件 → [TemplatePackageVerifier.verifyArchive]
 * （size + sha256）→ [TemplatePackageVerifier.validateArchive]（解析 + 安全限制）→ 原子改名。
 *
 * <p>所有方法都是阻塞 I/O，调用方负责切到 IO 线程。
 */
class TemplateCatalogClient(
    private val cacheDir: File =
        Environment.TEMPLATES_CACHE_DIR
            ?: File(File(System.getProperty("java.io.tmpdir") ?: "/tmp"), "acs-template-cache"),
    private val stagingDir: File =
        Environment.TEMPLATES_STAGING_DIR
            ?: File(File(System.getProperty("java.io.tmpdir") ?: "/tmp"), "acs-template-staging"),
    private val candidateProvider: (String, String) -> List<String> = { tag, fileName ->
      MirrorSources.candidates(tag, fileName)
    },
    private val downloader:
        (List<String>, File, String, (String) -> Unit) -> Boolean =
        { urls, dest, label, onOutput -> MirrorSources.download(urls, dest, label, onOutput) },
    private val publicKeys: Map<String, String> = TemplateCatalogKeys.PUBLIC_KEYS,
    private val requireSignature: Boolean = true,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    // 07a P6：core/app 的自生成 BuildConfig 不含 VERSION_CODE；运行时从 PackageManager 取。
    private val acsVersionCode: Int = AppUtils.getAppVersionCode(),
    private val now: () -> Long = { System.currentTimeMillis() },
) {

  private val log = LoggerFactory.getLogger(TemplateCatalogClient::class.java)

  /**
   * 拉取远程目录；离线时回退到缓存。
   *
   * @param forceRefresh 忽略新鲜缓存，强制联网
   * @return 目录（[TemplateCatalog.fromCache] 标记是否来自离线/缓存）
   */
  fun fetchCatalog(forceRefresh: Boolean = false): Result<TemplateCatalog> {
    val cacheFile = File(cacheDir, CATALOG_FILE)
    if (!forceRefresh && cacheFile.isFile && isFresh(cacheFile)) {
      runCatching { parseAndVerify(cacheFile.readText(Charsets.UTF_8)) }
          .onSuccess { return Result.success(it.copy(fromCache = true)) }
          .onFailure { log.warn("Cached template catalog is unusable; refreshing", it) }
    }

    val fetched = runCatching { downloadCatalog(cacheFile) }
    fetched.getOrNull()?.let { return Result.success(it) }
    log.warn("Template catalog download failed; trying offline cache", fetched.exceptionOrNull())

    if (cacheFile.isFile) {
      val cached =
          runCatching { parseAndVerify(cacheFile.readText(Charsets.UTF_8)).copy(fromCache = true) }
      cached
          .onSuccess { log.info("Template catalog served from offline cache '{}'", cacheFile) }
          .onFailure { log.warn("Offline template catalog cache is unusable", it) }
      if (cached.isSuccess) return cached
    }
    return Result.failure(
        fetched.exceptionOrNull() ?: IllegalStateException("Template catalog unavailable"))
  }

  /**
   * 下载并校验目录里的一个模板归档到 [dest]（覆盖写）。
   *
   * @param onProgress 下载进度回调 `(已下载字节, 总字节)`（底层下载无逐字节进度，只报起点与终点）
   */
  fun downloadTemplate(
      entry: TemplateCatalogEntry,
      dest: File,
      onProgress: (Long, Long) -> Unit = { _, _ -> },
  ): Result<File> =
      runCatching {
        require(TemplatePackageVerifier.isCompatible(entry, acsVersionCode)) {
          "Template '${entry.id}' requires newer app (minFormat=${entry.minFormat}, " +
              "minAcsVersionCode=${entry.minAcsVersionCode}, app=$acsVersionCode)"
        }
        val parent = dest.absoluteFile.parentFile ?: throw IllegalArgumentException("No parent directory for $dest")
        parent.mkdirs()
        stagingDir.mkdirs()
        val tmp = File(stagingDir, "${dest.name}.tmp")
        try {
          onProgress(0L, entry.size)
          val urls = candidateProvider(CATALOG_TAG, entry.fileName)
          require(urls.isNotEmpty()) { "No template download mirrors available" }
          val ok = downloader(urls, tmp, "[Templates]") { line -> log.debug("template download: {}", line) }
          require(ok) { "Failed to download template '${entry.fileName}'" }
          TemplatePackageVerifier.verifyArchive(tmp, entry.sha256, entry.size).getOrThrow()
          TemplatePackageVerifier.validateArchive(tmp).getOrThrow()
          if (dest.exists() && !dest.delete()) {
            throw IllegalStateException("Cannot replace existing file '${dest.name}'")
          }
          if (!tmp.renameTo(dest)) {
            throw IllegalStateException("Cannot move template into place at '${dest.absolutePath}'")
          }
          onProgress(entry.size, entry.size)
          log.info("Downloaded template '{}' ({} bytes)", entry.fileName, entry.size)
          dest
        } finally {
          if (tmp.exists()) tmp.delete()
        }
      }

  private fun downloadCatalog(cacheFile: File): TemplateCatalog {
    cacheDir.mkdirs()
    val tmp = File(cacheDir, "$CATALOG_FILE.tmp")
    try {
      val urls = candidateProvider(CATALOG_TAG, CATALOG_FILE)
      require(urls.isNotEmpty()) { "No template catalog mirrors available" }
      val ok = downloader(urls, tmp, "[Templates]") { line -> log.debug("catalog download: {}", line) }
      require(ok) { "Failed to download template catalog" }
      require(tmp.length() <= MAX_CATALOG_BYTES) {
        "Template catalog is ${tmp.length()} bytes, above the limit of $MAX_CATALOG_BYTES"
      }
      val catalog = parseAndVerify(tmp.readText(Charsets.UTF_8))
      if (cacheFile.exists() && !cacheFile.delete()) {
        throw IllegalStateException("Cannot replace cached template catalog '${cacheFile.name}'")
      }
      if (!tmp.renameTo(cacheFile)) {
        throw IllegalStateException("Cannot move template catalog into place")
      }
      log.info(
          "Template catalog fetched: {} template(s), updatedAt={}",
          catalog.templates.size,
          catalog.updatedAt,
      )
      return catalog
    } finally {
      if (tmp.exists()) tmp.delete()
    }
  }

  private fun parseAndVerify(text: String): TemplateCatalog {
    val catalog = TemplateCatalog.parse(text)
    if (requireSignature) {
      val canonical = TemplateCatalog.canonicalBytesForSignature(text)
      require(
          TemplatePackageVerifier.verifyCatalogSignature(
              canonical, catalog.signature, catalog.keyId, publicKeys)) {
        "Template catalog signature is missing or invalid"
      }
    }
    return catalog
  }

  private fun isFresh(cacheFile: File): Boolean {
    val age = now() - cacheFile.lastModified()
    return age in 0..cacheTtlMs
  }

  companion object {
    const val CATALOG_TAG = "templates-v1"
    const val CATALOG_FILE = "catalog.json"
    const val MAX_CATALOG_BYTES = 2L * 1024 * 1024
    const val DEFAULT_CACHE_TTL_MS = 24L * 60 * 60 * 1000
  }
}
