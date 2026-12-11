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
 *   along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.activities.IdeConfigurations

import android.util.Log
import com.tom.androidcodestudio.acsprovider.ACSProvider as ACSLibProvider
import com.tom.androidcodestudio.acsprovider.models.ACSConfig
import com.tom.androidcodestudio.acsprovider.utils.DownloadCallback
import com.tom.rv2ide.BuildConfig
import com.tom.rv2ide.utils.Environment
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * @author Mohammed-baqer-null @ https://github.com/Mohammed-baqer-null
 *
 * Interface reflection for ACS (Android Code Studio Build System Provider) Powered by the ACS
 * library
 */
object AcsCommandInterface {

  private const val TAG = "AcsCommandInterface"

  /** ACS download directory */
  private val ACS_DOWNLOAD_DIR = File("${Environment.HOME}/acs")
  private val ACS_TEMP_DIR = File("${Environment.TMP_DIR}")

  /** Lazy initialization of ACS library provider */
  private val acsLibProvider: ACSLibProvider by lazy {
    ACSLibProvider(downloadDir = ACS_DOWNLOAD_DIR, tempDir = ACS_TEMP_DIR, enableLogging = false)
  }

  /** Supported architectures for ACS packages */
  enum class Architecture(val value: String) {
    ARM64_V8A("arm64-v8a"),
    X86_64("x86_64"),
    ARM_V7A("armeabi-v7a"),
  }

  /** Available fields that can be retrieved from manifest */
  enum class ManifestField(val value: String) {
    VERSION("version"),
    URL("url"),
    FILENAME("filename"),
    SHA256("sha256"),
  }

  /** Result wrapper for ACS command execution */
  data class AcsResult(
      val success: Boolean,
      val output: String,
      val errorOutput: String,
      val exitCode: Int,
  )

  /** Package information from manifest */
  data class PackageInfo(
      val id: String,
      val architecture: String,
      val version: String,
      val filename: String,
      val url: String,
      val sha256: String,
  )

  /** ACS command builder for fluent API */
  class AcsCommandBuilder {
    private var manifestUrl: String? = null
    private var architecture: Architecture? = null
    private var packageId: String? = null
    private var version: String? = null
    private var field: ManifestField? = null
    private var directUrl: String? = null
    private var shouldDownload: Boolean = false
    private var shouldListVersions: Boolean = false
    private var shouldShowHelp: Boolean = false

    /** 下载进度回调（SDK 管理器装 NDK/CMake 时把源信息送进安装日志）。 */
    private var downloadProgress: ((bytes: Long, total: Long) -> Unit)? = null

    fun readFrom(manifestUrl: String): AcsCommandBuilder {
      this.manifestUrl = manifestUrl
      return this
    }

    fun getForArch(architecture: Architecture): AcsCommandBuilder {
      this.architecture = architecture
      return this
    }

    fun getField(field: ManifestField): AcsCommandBuilder {
      this.field = field
      return this
    }

    fun withPackageId(packageId: String): AcsCommandBuilder {
      this.packageId = packageId
      return this
    }

    fun withVersion(version: String): AcsCommandBuilder {
      this.version = version
      return this
    }

    fun listVersions(): AcsCommandBuilder {
      this.shouldListVersions = true
      return this
    }

    fun downloadFromUrl(url: String): AcsCommandBuilder {
      this.directUrl = url
      return this
    }

    fun enableDownload(): AcsCommandBuilder {
      this.shouldDownload = true
      return this
    }

    fun showHelp(): AcsCommandBuilder {
      this.shouldShowHelp = true
      return this
    }

    /** 注册下载进度回调；不注册则下载过程静默（旧行为）。 */
    fun withDownloadProgress(callback: (bytes: Long, total: Long) -> Unit): AcsCommandBuilder {
      this.downloadProgress = callback
      return this
    }

    /** Execute the built command */
    fun execute(): AcsResult {
      return try {
        if (shouldShowHelp) {
          return AcsResult(success = true, output = getHelpText(), errorOutput = "", exitCode = 0)
        }

        if (shouldListVersions) {
          return executeListVersions()
        }

        if (shouldDownload) {
          return executeDownload()
        }

        if (field != null) {
          return executeGetField()
        }

        if (directUrl != null) {
          return AcsResult(success = true, output = directUrl!!, errorOutput = "", exitCode = 0)
        }

        AcsResult(
            success = false,
            output = "",
            errorOutput = "No valid operation specified",
            exitCode = 1,
        )
      } catch (e: Exception) {
        AcsResult(success = false, output = "", errorOutput = "Error: ${e.message}", exitCode = 1)
      }
    }

    private fun executeListVersions(): AcsResult {
      return runBlocking {
        try {
          // 镜像优先，失败回退上游（见 AcsProvider.MIRROR_MANIFEST_URL）
          val jsonContent = downloadManifestWithFallback(manifestUrl!!, silent = true)
          val versions =
              acsLibProvider.listAvailableVersions(jsonContent, architecture!!.value, packageId)

          val output =
              if (versions.isEmpty()) {
                "No versions found for the specified criteria"
              } else {
                "Available versions:\n" + versions.joinToString("\n") { "  $it" }
              }

          AcsResult(success = true, output = output, errorOutput = "", exitCode = 0)
        } catch (e: Exception) {
          // 必须留日志：这段错误此前只塞进 errorOutput 显示在 flashbar 上，而 flashbar
          // 一闪而过、logcat 里什么都没有。用户报「加载不出 NDK 版本」时无从查起——
          // 是网络不通、manifest 结构变了、还是解析失败，全都看不出来。
          Log.e(
              TAG,
              "listVersions 失败: manifest=$manifestUrl arch=${architecture?.value} " +
                  "packageId=$packageId",
              e,
          )
          AcsResult(
              success = false,
              output = "",
              errorOutput = "Error: ${e.message}",
              exitCode = 1,
          )
        }
      }
    }

    /**
     * 下载 manifest：主源失败回退备用源（双向）。
     *
     * <p>传入的 [url] 是镜像或上游地址时，首次失败后改试另一侧
     * （见 [AcsProvider.otherManifestUrl]）；自定义地址直接抛错。
     * 回退仅覆盖「manifest 拉取」一步——包体下载（downloadPackage 内部）
     * 仍按 manifest 里写的 URL 走。
     */
    private suspend fun downloadManifestWithFallback(url: String, silent: Boolean): String {
      return try {
        acsLibProvider.downloadJson(url, silent = silent)
      } catch (e: Exception) {
        // 双向回退：主源失败试另一侧（主源按渠道与探测结果选，见
        // AcsProvider.getManifestUrl()）。自定义 URL 不回退。
        val other = AcsProvider.otherManifestUrl(url)
        if (other != null && other != url) {
          Log.w(TAG, "manifest 拉取失败，回退备用源: $url -> $other", e)
          acsLibProvider.downloadJson(other, silent = silent)
        } else {
          throw e
        }
      }
    }

    private fun executeDownload(): AcsResult {
      return runBlocking {
        try {
          val config =
              ACSConfig(
                  jsonUrl = manifestUrl,
                  architecture = architecture!!.value,
                  packageId = packageId,
                  version = version,
                  directUrl = directUrl,
                  shouldDownload = true,
                  // 双向回退：主源为镜像或上游时，备用源各取另一侧；自定义 URL 不回退。
                  fallbackJsonUrl = manifestUrl?.let { AcsProvider.otherManifestUrl(it) },
              )

          val file =
              acsLibProvider.downloadPackage(
                  config,
                  object : DownloadCallback {
                    override fun onProgress(
                        bytesDownloaded: Long,
                        totalBytes: Long,
                        percentage: Int,
                    ) {
                      downloadProgress?.invoke(bytesDownloaded, totalBytes)
                    }

                    override fun onComplete(file: File) {
                      // Download complete
                    }

                    override fun onError(error: Throwable) {
                      // Error during download
                    }
                  },
              )

          AcsResult(
              success = true,
              output = "Successfully downloaded: ${file.absolutePath}",
              errorOutput = "",
              exitCode = 0,
          )
        } catch (e: Exception) {
          AcsResult(success = false, output = "", errorOutput = "Error: ${e.message}", exitCode = 1)
        }
      }
    }

    private fun executeGetField(): AcsResult {
      return runBlocking {
        try {
          val config =
              ACSConfig(
                  jsonUrl = manifestUrl!!,
                  architecture = architecture!!.value,
                  packageId = packageId,
                  version = version,
                  getField = field!!.value,
                  // 同 executeDownload：双向回退。
                  fallbackJsonUrl = AcsProvider.otherManifestUrl(manifestUrl!!),
              )

          val fieldValue = acsLibProvider.getField(config)

          AcsResult(success = true, output = fieldValue, errorOutput = "", exitCode = 0)
        } catch (e: Exception) {
          AcsResult(success = false, output = "", errorOutput = "Error: ${e.message}", exitCode = 1)
        }
      }
    }

    private fun getHelpText(): String {
      return """
               Android Code Studio Build System Provider - Download and manage build system packages

               Usage: acs [OPTIONS]

               Options:
                 -r, --read-from <url>     JSON manifest URL to read from
                 -a, --get-for <arch>      Architecture to get (e.g., arm64-v8a, x86_64)
                 -f, --get <field>         Field to retrieve (e.g., version, url, filename)
                 -i, --id <package_id>     Package ID to filter by (e.g., android-native-kit)
                 -v, --version <version>   Specific version to get (e.g., 28.2.13676358)
                 -l, --list-versions       List all available versions for given architecture and ID
                     --get <url>           Direct URL to download
                 -d, --download            Download the file and verify checksum
                 -h, --help                Show this help message

               Examples:
                 # List available versions for android-native-kit on arm64-v8a
                 acs -r https://example.com/manifest.json --get-for arm64-v8a -i android-native-kit --list-versions

                 # Get version for specific package and version
                 acs -r https://example.com/manifest.json --get-for arm64-v8a -i android-native-kit -v 28.2.13676358 -f version

                 # Download specific version of package
                 acs -r https://example.com/manifest.json --get-for arm64-v8a -i android-native-kit -v 29.0.14033849 --download
             """
                 .trimIndent()
    }

    /** Get the command arguments as array (for compatibility) */
    fun buildArgs(): Array<String> {
      val args = mutableListOf<String>()
      manifestUrl?.let { args.addAll(listOf("-r", it)) }
      architecture?.let { args.addAll(listOf("-a", it.value)) }
      field?.let { args.addAll(listOf("-f", it.value)) }
      packageId?.let { args.addAll(listOf("-i", it)) }
      version?.let { args.addAll(listOf("-v", it)) }
      if (shouldListVersions) args.add("--list-versions")
      directUrl?.let { args.addAll(listOf("--get", it)) }
      if (shouldDownload) args.add("-d")
      if (shouldShowHelp) args.add("-h")
      return args.toTypedArray()
    }
  }

  /** Create a new ACS command builder */
  fun newCommand(): AcsCommandBuilder = AcsCommandBuilder()

  /** List available versions for a package */
  fun listVersions(manifestUrl: String, architecture: Architecture, packageId: String): AcsResult {
    return newCommand()
        .readFrom(manifestUrl)
        .getForArch(architecture)
        .withPackageId(packageId)
        .listVersions()
        .execute()
  }

  /** Get specific field value for a package */
  fun getPackageField(
      manifestUrl: String,
      architecture: Architecture,
      packageId: String,
      field: ManifestField,
      version: String? = null,
  ): AcsResult {
    val command =
        newCommand()
            .readFrom(manifestUrl)
            .getForArch(architecture)
            .withPackageId(packageId)
            .getField(field)

    version?.let { command.withVersion(it) }

    return command.execute()
  }

  /** Download a package with verification */
  fun downloadPackage(
      manifestUrl: String,
      architecture: Architecture,
      packageId: String,
      version: String? = null,
      onProgress: ((bytes: Long, total: Long) -> Unit)? = null,
  ): AcsResult {
    val command =
        newCommand()
            .readFrom(manifestUrl)
            .getForArch(architecture)
            .withPackageId(packageId)
            .enableDownload()

    onProgress?.let { command.withDownloadProgress(it) }
    version?.let { command.withVersion(it) }

    return command.execute()
  }

  /** Download directly from URL */
  fun downloadFromUrl(url: String): AcsResult {
    return newCommand().downloadFromUrl(url).enableDownload().execute()
  }

  /** Check if ACS is available (library is always available) */
  fun isAcsAvailable(): Boolean {
    return try {
      ACS_DOWNLOAD_DIR.exists() || ACS_DOWNLOAD_DIR.mkdirs()
    } catch (e: Exception) {
      false
    }
  }

  /** Get ACS help output */
  fun getHelp(): AcsResult {
    return newCommand().showHelp().execute()
  }
}

/** Updated AcsProvider using the new command interface */
object AcsProvider {

  const val REPO_HOST = "github.com"
  const val REPO_OWNER = "AndroidCSOfficial"
  const val REPO_NAME = "android-code-studio"
  const val ACS_BUILD_SYSTEM_REPONAME = "acs-build-system"
  const val ACS_BUILD_SYSTEM_REPOURL = "https://$REPO_HOST/$REPO_OWNER/$ACS_BUILD_SYSTEM_REPONAME"

  /**
   * 镜像 manifest（Gitee）。
   *
   * <p><b>为什么有 Gitee 镜像</b>：上游 manifest 与其指向的包全部托管在
   * `github.com/AndroidCSOfficial/acs-build-system/releases`——国内设备实测
   * `github.com` 主站与 Release 下载域均超时（NDK ~180MB 根本下不动），
   * 这是「首次安装卡在 SDK/NDK 下载」的根因。Gitee 镜像实测 700KB/s+。
   *
   * <p>镜像包由 `wu-yongchengsvip_admin/android-acs-mirror` 仓库的 release 承载
   * （`ndk-r28-v1`、`ndk-r31-v1` 两个 tag，2026-12-11 从旧仓 `acs-mirror` /
   * `acs-ndk-mirror` 迁入；manifest 由 `tools/gen-acs-manifests.py` 生成）：
   * - manifest 本体：`android-acs-mirror` 根目录的 raw 文件（跟随 master 更新）
   * - 大包（>100MB，Gitee 单文件上限）切成 95MB 分卷，manifest 里以
   *   `parts` 数组给出各分卷 URL（客户端顺序下载→拼接→sha256 校验）
   * - 小包原样单 URL
   *
   * <p>sha256 与上游完全一致（转存不重打包），校验逻辑不变。
   */
  const val MIRROR_MANIFEST_URL =
      "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/raw/master/acs-manifest.json"

  /**
   * GitHub 侧 manifest（本仓库）。
   *
   * <p><b>为什么不再指向上游 `AndroidCSOfficial/acs-build-system`</b>：上游清单停在
   * 2025-09，NDK 最高 29、没有 31；而 SDK 管理器列出的 NDK 版本来自 Google 官方仓库
   * （含 31+）。常规版以 GitHub 为主源，装 NDK 31 时上游清单「拉取成功但版本不存在」，
   * 旧回退只覆盖拉取失败（已修，见 acsprovider 的 fetchManifestAndFindEntry），但每次
   * 都要绕一趟。改为指向本仓库的清单：与 Gitee 版同内容（同一批资产转存到 GitHub
   * android-acs），只是包 URL 的仓库不同。
   *
   * <p>该文件随代码一起提交（仓库根目录），改清单走正常 PR 流程。
   */
  const val GITHUB_MANIFEST_URL =
      "https://raw.githubusercontent.com/706412584/android-acs/refs/heads/dev/acs-manifest-github.json"

  /** 兼容保留：上游 manifest 地址（GitHub）。新代码请用 [GITHUB_MANIFEST_URL]。 */
  val getUpstreamManifestUrl: String =
      "${ACS_BUILD_SYSTEM_REPOURL}/raw/refs/heads/main/acs-manifest.json"

  /**
   * 当前应先用的 manifest 源。
   *
   * <p>两份清单内容相同，只是包 URL 指向的仓库不同（Gitee 版的包在 Gitee 镜像仓，
   * GitHub 版的包在 GitHub）。**选哪份清单，等于选包从哪个仓库下载**，所以它与组件
   * 下载用同一套渠道顺序（[com.tom.rv2ide.utils.MirrorSources.orderedBases]）：
   * 常规版先 GitHub、CN 版先 Gitee；探测不通的 GitHub 直连会被跳过，此时常规版也用
   * Gitee 清单——否则要等它超时才知道走不通。
   *
   * <p><b>清单永远不经转发站</b>：清单里同时携带包的 URL 与 sha256，是组件下载的
   * 信任锚点（[ReleaseAssets] 侧的信任锚是钉在 APK 里的哈希，转发站只做搬运改不了
   * 内容；而这里的哈希来自清单本身）。清单若从 gh-proxy.com 等第三方取，代理可
   * 同时替换包 URL 与 sha256，后续校验形同虚设，最终装进 SDK 的 NDK/CMake 二进制
   * 会在构建时被执行。因此这里只从作者可控源（GitHub 直连 raw / Gitee）取清单；
   * 转发站只用于下载**哈希已钉死**的资产。GitHub 直连不通时直接用 Gitee 清单
   * （Gitee 版包 URL 全在 Gitee，不存在「清单拿到了、包还在等超时」的错位）。
   *
   * <p>做成函数：探测结果随网络变化，不能在类加载时定死。
   */
  fun getManifestUrl(): String {
    val ms = com.tom.rv2ide.utils.MirrorSources
    val first = ms.orderedBases().firstOrNull() ?: return MIRROR_MANIFEST_URL
    return when (first) {
      ms.GITEE_RELEASE_BASE -> MIRROR_MANIFEST_URL
      // GitHub 直连可用：GitHub 清单（包也在 GitHub）。
      ms.GITHUB_RELEASE_BASE -> GITHUB_MANIFEST_URL
      // 首选是转发站 = GitHub 直连探测不通：用 Gitee 清单，**不要**把转发站前缀
      // 拼到清单上（见方法 KDoc 的信任链说明）。Gitee 版清单里的包 URL 全在 Gitee，
      // 与清单同源，不存在错位。
      else -> MIRROR_MANIFEST_URL
    }
  }

  /**
   * 与 [url] 互为备用的另一 manifest 源；自定义 URL 返回 null（不回退）。
   *
   * <p>供拉取回退（downloadManifestWithFallback）与包下载回退
   * （ACSConfig.fallbackJsonUrl）共用，保证两条路径的回退方向一致。
   *
   * <p>识别转发站包裹的 GitHub 清单：剥掉前缀后按原地址匹配。
   */
  fun otherManifestUrl(url: String): String? {
    val bare =
        com.tom.rv2ide.utils.MirrorSources.GITHUB_PROXY_PREFIXES.fold(url) { u, p ->
          if (u.startsWith(p)) u.removePrefix(p) else u
        }
    return when (bare) {
      MIRROR_MANIFEST_URL -> GITHUB_MANIFEST_URL
      GITHUB_MANIFEST_URL -> MIRROR_MANIFEST_URL
      // 旧调用方若仍传上游地址，回退到镜像（保持原回退方向）
      getUpstreamManifestUrl -> MIRROR_MANIFEST_URL
      else -> null
    }
  }

  /** Enhanced ACS runner with proper command interface */
  fun acsRunner(
      packageId: String,
      artifactVersion: String? = null,
      arch: AcsCommandInterface.Architecture,
      onProgress: ((bytes: Long, total: Long) -> Unit)? = null,
  ): AcsCommandInterface.AcsResult {
    return if (artifactVersion != null) {
      AcsCommandInterface.downloadPackage(
          manifestUrl = getManifestUrl(),
          architecture = arch,
          packageId = packageId,
          version = artifactVersion,
          onProgress = onProgress,
      )
    } else {
      AcsCommandInterface.downloadPackage(
          manifestUrl = getManifestUrl(),
          architecture = arch,
          packageId = packageId,
          onProgress = onProgress,
      )
    }
  }

  /** List available versions for a package */
  fun listAvailableVersions(
      packageId: String,
      arch: AcsCommandInterface.Architecture,
  ): AcsCommandInterface.AcsResult {
    return AcsCommandInterface.listVersions(
        manifestUrl = getManifestUrl(),
        architecture = arch,
        packageId = packageId,
    )
  }

  /** Get package version information */
  fun getPackageVersion(
      packageId: String,
      arch: AcsCommandInterface.Architecture,
      version: String? = null,
  ): AcsCommandInterface.AcsResult {
    return AcsCommandInterface.getPackageField(
        manifestUrl = getManifestUrl(),
        architecture = arch,
        packageId = packageId,
        field = AcsCommandInterface.ManifestField.VERSION,
        version = version,
    )
  }

  /** Get package URL */
  fun getPackageUrl(
      packageId: String,
      arch: AcsCommandInterface.Architecture,
      version: String? = null,
  ): AcsCommandInterface.AcsResult {
    return AcsCommandInterface.getPackageField(
        manifestUrl = getManifestUrl(),
        architecture = arch,
        packageId = packageId,
        field = AcsCommandInterface.ManifestField.URL,
        version = version,
    )
  }
}
