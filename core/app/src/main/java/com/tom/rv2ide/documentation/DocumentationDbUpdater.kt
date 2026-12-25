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

package com.tom.rv2ide.documentation

import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallResult
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus
import com.tom.rv2ide.documentation.utils.decompressPlainBrotli
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import org.slf4j.LoggerFactory

/**
 * 文档内容包更新（04 Phase 3）：从组件源下载 `documentation.db.br` 并交给
 * [DocumentationDbInstaller.installPackage] 校验/比较版本/原子替换。
 *
 * <p>渠道顺序由 [MirrorSources.candidates] 决定（常规版 GitHub 直连 → Gitee → 转发站；
 * CN 版 Gitee 优先）。发布 tag [RELEASE_TAG] 在 GitHub 与 Gitee 上须同名同内容地提供：
 * - [ASSET_NAME] = `documentation.db.br`：`tools/docdb/pack.py` 产出的外层 Brotli 包
 *   （无字典；库内 `Content`/`Templates` 行才用共享字典）；
 * - [SHA256_ASSET_NAME] = `documentation.db.br.sha256`：`<hex>  documentation.db.br` 校验文件。
 *
 * <p>sha256 来源优先级：[expectedSha256] → [PINNED_SHA256] → 同 tag 的 `.sha256` 资产；
 * 不匹配或拿不到 sha256 时拒绝安装（不会「只下载不校验」）。
 *
 * <p>阻塞 I/O，调用方在 IO 线程调用。
 */
object DocumentationDbUpdater {

  const val RELEASE_TAG = "docdb-v1"
  const val ASSET_NAME = "documentation.db.br"
  const val SHA256_ASSET_NAME = "$ASSET_NAME.sha256"

  /**
   * `docdb-v1/documentation.db.br` 的 SHA-256（与 `pack.py` 产物及同 tag 的 `.sha256` 侧车一致）。
   * `tools/publish-docdb.ps1` 上传前会核对。重新打包内容后须同步更新此值；否则回退到同 tag
   * 的 `.sha256` 侧车文件，仍能拒绝损坏/截断的下载，但不能防镜像被整体替换。
   */
  const val PINNED_SHA256: String = "80d26d48dbbbcb9b75e6bb2f4cda2e13baa417fbb2533039bcc6ea26768273bf"

  private val log = LoggerFactory.getLogger(DocumentationDbUpdater::class.java)

  /**
   * 下载并安装最新内容包。
   *
   * @param expectedSha256 期望的包 SHA-256（调用方显式指定；不匹配拒绝安装）
   * @param pinnedSha256 发布钉死的 SHA-256；测试可传空串以覆盖侧车回退路径
   * @return 安装结果；`installed=false` 时按 [InstallResult.status] 区分「已是最新」与失败
   */
  @JvmStatic
  @JvmOverloads
  fun downloadAndInstall(
      expectedSha256: String? = null,
      pinnedSha256: String = PINNED_SHA256,
      target: File? = Environment.DOC_DB,
      stagingDir: File? = null,
      candidates: (String, String) -> List<String> = { tag, name ->
        MirrorSources.candidates(tag, name)
      },
      download: (List<String>, File, String, (String) -> Unit) -> Boolean = { urls, dest, label, onOutput ->
        MirrorSources.download(urls, dest, label, onOutput)
      },
      onOutput: (String) -> Unit = {},
  ): InstallResult {
    val staging = stagingDir ?: Environment.TMP_DIR ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
    val compressed = File(staging, "$ASSET_NAME.download")
    val sidecar = File(staging, "$SHA256_ASSET_NAME.download")
    val decompressed = decompressedFileFor(compressed)
    try {
      staging.mkdirs()
      listOf(compressed, sidecar, decompressed).forEach { if (it.exists()) it.delete() }

      val urls = candidates(RELEASE_TAG, ASSET_NAME)
      if (urls.isEmpty()) {
        return failure(InstallStatus.DOWNLOAD_FAILED, "No documentation mirrors available")
      }
      val ok = download(urls, compressed, "[DocDb]") { line -> onOutput(line) }
      if (!ok || !compressed.isFile || compressed.length() == 0L) {
        log.warn("Failed to download documentation content package from {} mirror(s)", urls.size)
        return failure(InstallStatus.DOWNLOAD_FAILED, "Download failed")
      }

      val wantedSha =
          expectedSha256?.trim()?.takeIf { it.isNotEmpty() }
              ?: pinnedSha256.trim().takeIf { it.isNotEmpty() }
      val sha = wantedSha ?: downloadSidecarSha(sidecar, candidates, download, onOutput)
      if (sha == null) {
        log.warn("No sha256 available for documentation content package; refusing to install")
        return failure(InstallStatus.VERIFY_FAILED, "sha256 unavailable")
      }

      val result = installDownloadedPackage(compressed, target, sha, ::decompressPlainBrotliFile)
      log.info(
          "Documentation content package result: installed={}, version={}, status={}, message={}",
          result.installed,
          result.version,
          result.status,
          result.message)
      return result
    } catch (e: Exception) {
      log.warn("Documentation content package update failed", e)
      return failure(InstallStatus.INSTALL_FAILED, e.message ?: "Update failed")
    } finally {
      listOf(compressed, sidecar, decompressed).forEach { if (it.exists()) it.delete() }
    }
  }

  /**
   * 校验已下载包的 sha256、解压并交给 [DocumentationDbInstaller.installPackage]。
   *
   * @param decompress 测试可替换的解压步骤（真实实现依赖 brotli4j Android 原生库）
   */
  internal fun installDownloadedPackage(
      compressed: File,
      target: File?,
      expectedSha256: String,
      decompress: (File, File) -> Boolean,
  ): InstallResult {
    val decompressed = decompressedFileFor(compressed)
    return try {
      val actual = DocumentationDbInstaller.sha256Hex(compressed)
      if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
        log.warn("Documentation package sha256 mismatch: expected {}, got {}", expectedSha256, actual)
        return failure(InstallStatus.VERIFY_FAILED, "sha256 mismatch")
      }
      if (decompressed.exists()) decompressed.delete()
      if (!decompress(compressed, decompressed) || !decompressed.isFile || decompressed.length() == 0L) {
        log.warn("Cannot decompress documentation content package")
        return failure(InstallStatus.VERIFY_FAILED, "Cannot decompress documentation package")
      }
      DocumentationDbInstaller.installPackage(
          decompressed,
          target = target,
          expectedSha256 = null,
          source = DocumentationDbInstaller.Source.DOWNLOADED,
      )
    } catch (e: Exception) {
      log.warn("Failed to install documentation content package", e)
      failure(InstallStatus.INSTALL_FAILED, e.message ?: "Install failed")
    } finally {
      if (decompressed.exists()) decompressed.delete()
    }
  }

  /** Parses the first 64-hex token of a `sha256sum`-style sidecar (`<hex>  <file>`). */
  @JvmStatic
  fun parseSha256Sidecar(text: String): String? {
    val token = text.trim().split(Regex("\\s+"), limit = 2).firstOrNull()?.trim() ?: return null
    if (token.length != 64) return null
    if (!token.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return token.lowercase()
  }

  private fun downloadSidecarSha(
      sidecar: File,
      candidates: (String, String) -> List<String>,
      download: (List<String>, File, String, (String) -> Unit) -> Boolean,
      onOutput: (String) -> Unit,
  ): String? =
      try {
        val shaUrls = candidates(RELEASE_TAG, SHA256_ASSET_NAME)
        if (shaUrls.isEmpty()) {
          null
        } else if (download(shaUrls, sidecar, "[DocDb sha256]") { line -> onOutput(line) } &&
            sidecar.isFile &&
            sidecar.length() in 1..MAX_SIDECAR_BYTES) {
          parseSha256Sidecar(sidecar.readText())
        } else {
          null
        }
      } catch (e: Exception) {
        log.warn("Failed to download documentation sha256 sidecar", e)
        null
      }

  private fun decompressPlainBrotliFile(compressed: File, out: File): Boolean =
      try {
        compressed.inputStream().use { input ->
          out.outputStream().use { output -> decompressPlainBrotli(input, output) }
        }
        true
      } catch (e: Exception) {
        log.warn("Failed to decompress documentation content package", e)
        false
      }

  private fun decompressedFileFor(compressed: File): File =
      File(compressed.parentFile, "${compressed.name}.db")

  private fun failure(status: InstallStatus, message: String): InstallResult =
      InstallResult(false, null, message, status)

  /** A `sha256sum` sidecar is `<64 hex>  <name>`; anything larger is not a sidecar. */
  private const val MAX_SIDECAR_BYTES = 4096L
}
