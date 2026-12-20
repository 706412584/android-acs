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

import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.MirrorSources
import java.io.File
import org.slf4j.LoggerFactory

/**
 * 文档内容包更新（04 Phase 3）：从组件源下载 `documentation.db` 并交给
 * [DocumentationDbInstaller.installPackage] 校验/比较版本/原子替换。
 *
 * <p>渠道顺序由 [MirrorSources.candidates] 决定（常规版 GitHub 直连 → Gitee → 转发站；
 * CN 版 Gitee 优先）。发布资产 `docdb-v1/documentation.db` 须在 GitHub 与 Gitee 同名同内容；
 * 发布前用 `tools/docdb/build.py --plain` 产出（当前运行时无 brotli4j，暂不接受 `.br` 外层
 * 压缩包，等 brotli4j 接入后再加）。
 *
 * <p>阻塞 I/O，调用方在 IO 线程调用。
 */
object DocumentationDbUpdater {

  const val RELEASE_TAG = "docdb-v1"
  const val ASSET_NAME = "documentation.db"

  private val log = LoggerFactory.getLogger(DocumentationDbUpdater::class.java)

  /**
   * 下载并安装最新内容包。
   *
   * @param expectedSha256 期望的包 SHA-256（发布方钉死；不匹配拒绝安装）
   * @return 安装结果；`installed=false` 表示包不比已安装的新（跳过）
   */
  @JvmStatic
  @JvmOverloads
  fun downloadAndInstall(
      expectedSha256: String? = null,
      target: File? = Environment.DOC_DB,
      stagingDir: File? = null,
      candidates: (String, String) -> List<String> = { tag, name ->
        MirrorSources.candidates(tag, name)
      },
      download: (List<String>, File, String, (String) -> Unit) -> Boolean = { urls, dest, label, onOutput ->
        MirrorSources.download(urls, dest, label, onOutput)
      },
      onOutput: (String) -> Unit = {},
  ): DocumentationDbInstaller.InstallResult {
    val staging = stagingDir ?: Environment.TMP_DIR ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
    val tmp = File(staging, "$ASSET_NAME.download")
    try {
      staging.mkdirs()
      if (tmp.exists()) tmp.delete()
      val urls = candidates(RELEASE_TAG, ASSET_NAME)
      if (urls.isEmpty()) {
        return DocumentationDbInstaller.InstallResult(false, null, "No documentation mirrors available")
      }
      val ok = download(urls, tmp, "[DocDb]") { line -> onOutput(line) }
      if (!ok || !tmp.isFile) {
        log.warn("Failed to download documentation content package from {} mirror(s)", urls.size)
        return DocumentationDbInstaller.InstallResult(false, null, "Download failed")
      }
      val result =
          DocumentationDbInstaller.installPackage(
              tmp,
              target = target,
              expectedSha256 = expectedSha256,
              source = DocumentationDbInstaller.Source.DOWNLOADED,
          )
      log.info(
          "Documentation content package result: installed={}, version={}, message={}",
          result.installed,
          result.version,
          result.message)
      return result
    } finally {
      if (tmp.exists()) tmp.delete()
    }
  }
}
