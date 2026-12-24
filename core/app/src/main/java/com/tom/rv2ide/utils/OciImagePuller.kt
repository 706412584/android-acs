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
import com.tom.rv2ide.proot.AndroidFileOps
import com.tom.rv2ide.proot.FileOps
import com.tom.rv2ide.proot.LinuxContainer
import com.tom.rv2ide.proot.ProotLayout
import com.tom.rv2ide.proot.RootfsArchive
import com.tom.rv2ide.proot.RootfsInstaller
import com.tom.rv2ide.proot.UbuntuBase
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale

/** 解析后的镜像引用（默认 Docker Hub 与 `library/` 命名空间）。 */
data class ImageRef(
  val registry: String,
  val repository: String,
  val tag: String,
  val digest: String? = null,
) {
  /** 用于 /manifests/<reference> 的标签或 digest。 */
  val reference: String
    get() = digest ?: tag

  /** 实际发起 HTTP 请求的 Registry API 主机名。 */
  val apiHost: String
    get() = if (registry == "docker.io") "registry-1.docker.io" else registry

  val canonical: String
    get() = "$registry/$repository:$tag" + (digest?.let { "@$it" } ?: "")
}

/** 镜像清单列表（manifest list / OCI index）中的一个描述符。 */
data class OciManifestDescriptor(
  val digest: String,
  val mediaType: String = "",
  val os: String = "",
  val architecture: String = "",
  val variant: String = "",
)

/** `WWW-Authenticate: Bearer ...` 的解析结果。 */
data class BearerChallenge(
  val realm: String,
  val service: String?,
  val scope: String?,
)

/**
 * 从 OCI/Docker Registry 拉取镜像并导入为 rootfs。
 *
 * <p>只使用 `HttpURLConnection` + commons-compress + org.json，没有引入新依赖。支持：
 * Docker Hub 默认命名空间、显式 registry、tag/digest、`/v2/` Bearer 认证挑战、
 * manifest list / OCI index 的平台选择（arm64 / armhf）、逐层下载与 sha256 校验、
 * gzip 与未压缩 tar、OCI whiteout、权限与符号链接保留。
 */
object OciImagePuller {
  private const val LABEL = "[OCI]"
  private const val CONNECT_TIMEOUT_MS = 20_000
  private const val READ_TIMEOUT_MS = 120_000
  private const val BUFFER_SIZE = 64 * 1024
  private const val MIN_FREE_BYTES = 64L * 1024 * 1024

  private const val MANIFEST_ACCEPT =
    "application/vnd.oci.image.index.v1+json," +
      "application/vnd.docker.distribution.manifest.list.v2+json," +
      "application/vnd.oci.image.manifest.v1+json," +
      "application/vnd.docker.distribution.manifest.v2+json"

  private const val SINGLE_MANIFEST_ACCEPT =
    "application/vnd.oci.image.manifest.v1+json," +
      "application/vnd.docker.distribution.manifest.v2+json"

  private val DIGEST_SHA256 = Regex("^sha256:[0-9a-fA-F]{64}$")
  private val TAG_PATTERN = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$")
  private val REPO_PATTERN = Regex("^[A-Za-z0-9._/-]+$")

  // ---------- 纯辅助函数 ----------

  /**
   * 解析镜像引用：`registry/repo:tag`、`repo:tag`、`repo`、`repo@sha256:...`。
   * 无 registry 时默认 `docker.io`；单段仓库名补 `library/`；无 tag 默认 `latest`。
   */
  @JvmStatic
  fun parseImageRef(input: String): ImageRef? {
    val raw = input.trim()
    if (raw.isEmpty() || raw.any { it.isWhitespace() }) return null
    var namePart = raw
    var digest: String? = null
    val at = raw.indexOf('@')
    if (at >= 0) {
      namePart = raw.substring(0, at)
      val d = raw.substring(at + 1)
      if (!DIGEST_SHA256.matches(d)) return null
      digest = "sha256:" + d.substring(7).lowercase(Locale.US)
    }
    if (namePart.isEmpty()) return null
    var tag = "latest"
    val lastSlash = namePart.lastIndexOf('/')
    val colon = namePart.lastIndexOf(':')
    if (colon > lastSlash) {
      tag = namePart.substring(colon + 1)
      namePart = namePart.substring(0, colon)
      if (tag.isEmpty() || !TAG_PATTERN.matches(tag)) return null
    }
    if (namePart.isEmpty() || namePart.startsWith("/") || namePart.endsWith("/")) return null
    val segments = namePart.split('/')
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
    val first = segments.first()
    val hasRegistry =
      segments.size > 1 &&
        (first.contains('.') || first.contains(':') || first.equals("localhost", true))
    val registryRaw: String
    var repository: String
    if (hasRegistry) {
      registryRaw = first
      repository = segments.drop(1).joinToString("/")
    } else {
      registryRaw = "docker.io"
      repository = if (segments.size == 1) "library/${segments[0]}" else segments.joinToString("/")
    }
    if (repository.isEmpty() || !REPO_PATTERN.matches(repository)) return null
    if (repository.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    val lowerRegistry = registryRaw.lowercase(Locale.US)
    val registry =
      when (lowerRegistry) {
        "docker.io", "index.docker.io", "registry-1.docker.io" -> "docker.io"
        else -> registryRaw
      }
    if (registry == "docker.io" && !repository.contains('/')) {
      repository = "library/$repository"
    }
    return ImageRef(registry = registry, repository = repository, tag = tag, digest = digest)
  }

  @JvmStatic
  fun parseBearerChallenge(header: String?): BearerChallenge? {
    if (header == null) return null
    val trimmed = header.trim()
    if (!trimmed.startsWith("Bearer", ignoreCase = true)) return null
    val rest = trimmed.substring(6).trim()
    val params = LinkedHashMap<String, String>()
    var i = 0
    while (i < rest.length) {
      while (i < rest.length && (rest[i] == ',' || rest[i].isWhitespace())) i++
      if (i >= rest.length) break
      val eq = rest.indexOf('=', i)
      if (eq < 0) break
      val key = rest.substring(i, eq).trim().lowercase(Locale.US)
      i = eq + 1
      while (i < rest.length && rest[i].isWhitespace()) i++
      val value: String
      if (i < rest.length && rest[i] == '"') {
        i++
        val sb = StringBuilder()
        while (i < rest.length && rest[i] != '"') {
          if (rest[i] == '\\' && i + 1 < rest.length) {
            sb.append(rest[i + 1])
            i += 2
          } else {
            sb.append(rest[i])
            i++
          }
        }
        if (i < rest.length && rest[i] == '"') i++
        value = sb.toString()
      } else {
        val start = i
        while (i < rest.length && rest[i] != ',') i++
        value = rest.substring(start, i).trim()
      }
      params[key] = value
    }
    val realm = params["realm"] ?: return null
    return BearerChallenge(realm = realm, service = params["service"], scope = params["scope"])
  }

  @JvmStatic
  fun parseManifestList(json: String): List<OciManifestDescriptor>? {
    return try {
      val root = JSONObject(json)
      val arr = root.optJSONArray("manifests") ?: return null
      val list = ArrayList<OciManifestDescriptor>(arr.length())
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val digest = o.optString("digest", "")
        if (digest.isEmpty()) continue
        val platform = o.optJSONObject("platform")
        list +=
          OciManifestDescriptor(
            digest = digest,
            mediaType = o.optString("mediaType", ""),
            os = platform?.optString("os", "").orEmpty(),
            architecture = platform?.optString("architecture", "").orEmpty(),
            variant = platform?.optString("variant", "").orEmpty(),
          )
      }
      list
    } catch (_: Exception) {
      null
    }
  }

  @JvmStatic
  fun ociArchitectureForAbi(abi: String): String =
    when (abi.lowercase(Locale.US)) {
      "arm64", "arm64-v8a", "aarch64" -> "arm64"
      "armhf", "arm", "armeabi-v7a", "armv7" -> "arm"
      "amd64", "x86_64" -> "amd64"
      "386", "x86" -> "386"
      else -> abi.lowercase(Locale.US)
    }

  @JvmStatic
  fun selectManifestPlatform(
    manifestListJson: String,
    abi: String,
  ): OciManifestDescriptor? {
    val manifests = parseManifestList(manifestListJson) ?: return null
    return selectManifestPlatform(manifests, abi)
  }

  /**
   * 从 manifest list 中按 ABI 选平台：arm64 -> linux/arm64（优先 v8），
   * armhf -> linux/arm（优先 v7）。
   */
  @JvmStatic
  fun selectManifestPlatform(
    manifests: List<OciManifestDescriptor>,
    abi: String,
  ): OciManifestDescriptor? {
    val arch = ociArchitectureForAbi(abi)
    val matches =
      manifests.filter {
        (it.os.isBlank() || it.os.equals("linux", ignoreCase = true)) &&
          it.architecture.equals(arch, ignoreCase = true)
      }
    if (matches.isEmpty()) return null
    val preferredVariant =
      when (arch) {
        "arm64" -> "v8"
        "arm" -> "v7"
        else -> ""
      }
    if (preferredVariant.isNotEmpty()) {
      matches.firstOrNull { it.variant.equals(preferredVariant, ignoreCase = true) }?.let {
        return it
      }
    }
    return matches.first()
  }

  /**
   * 归一化 tar 条目路径：去掉前导 `/` 与 `.` 段，拒绝包含 `..` 的路径穿越条目。
   * 返回相对路径；无效条目返回 null。
   */
  @JvmStatic
  fun normalizeEntryPath(raw: String): String? {
    if (raw.isEmpty() || raw.indexOf('\u0000') >= 0) return null
    val normalized = raw.replace('\\', '/')
    val parts =
      normalized.trimStart('/').split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.isEmpty()) return null
    if (parts.any { it == ".." }) return null
    return parts.joinToString("/")
  }

  /**
   * 处理单个 OCI whiteout 条目（`.wh.<name>` 删除目标；`.wh..wh..opq` 清空目录）。
   * 不跟随符号链接；路径越界时不做任何操作。
   *
   * @return 该条目是否被识别为 whiteout 并处理
   */
  @JvmStatic
  fun applyWhiteout(
    stagingDir: File,
    entryName: String,
  ): Boolean {
    val path = normalizeEntryPath(entryName) ?: return false
    val slash = path.lastIndexOf('/')
    val parentRel = if (slash >= 0) path.substring(0, slash) else ""
    val base = if (slash >= 0) path.substring(slash + 1) else path
    if (base != ".wh..wh..opq" && !base.startsWith(".wh.")) return false
    val baseCanon =
      runCatching { stagingDir.canonicalFile.toPath() }.getOrNull() ?: return false
    val parentDir = if (parentRel.isEmpty()) stagingDir else File(stagingDir, parentRel)
    val parentCanon =
      runCatching { parentDir.canonicalFile.toPath() }.getOrNull() ?: return false
    if (!parentCanon.startsWith(baseCanon)) return false
    if (base == ".wh..wh..opq") {
      if (!parentDir.exists() && !Files.isSymbolicLink(parentDir.toPath())) return true
      if (!parentDir.isDirectory || Files.isSymbolicLink(parentDir.toPath())) return false
      for (child in parentDir.listFiles().orEmpty()) {
        UbuntuFs.deleteTreeNoFollow(child)
      }
      return true
    }
    val targetName = base.removePrefix(".wh.")
    if (targetName.isEmpty() || targetName == "." || targetName == ".." || targetName.contains('/')) {
      return false
    }
    val target = File(parentDir, targetName)
    val targetParentCanon =
      runCatching { target.parentFile?.canonicalFile?.toPath() }.getOrNull() ?: return false
    if (!targetParentCanon.startsWith(baseCanon)) return false
    UbuntuFs.deleteTreeNoFollow(target)
    return true
  }

  @JvmStatic
  fun applyWhiteouts(
    stagingDir: File,
    entryNames: List<String>,
  ): Int = entryNames.count { applyWhiteout(stagingDir, it) }

  @JvmStatic
  fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  @JvmStatic
  fun sha256OfFile(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered(BUFFER_SIZE).use { input ->
      val buf = ByteArray(BUFFER_SIZE)
      while (true) {
        val read = input.read(buf)
        if (read < 0) break
        digest.update(buf, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  @JvmStatic
  fun verifyDigest(
    bytes: ByteArray,
    digest: String,
  ): Boolean {
    if (!digest.startsWith("sha256:")) return false
    val expected = digest.substringAfter("sha256:").lowercase(Locale.US)
    return expected.length == 64 && expected == sha256Hex(bytes)
  }

  // ---------- 拉取入口 ----------

  /**
   * 拉取镜像并安装为 [targetRootfsName]。
   *
   * @return 成功返回 null；失败返回错误信息
   */
  @JvmStatic
  @JvmOverloads
  fun pull(
    context: Context,
    imageRef: String,
    targetRootfsName: String,
    onOutput: (String) -> Unit = {},
  ): String? {
    val ref = parseImageRef(imageRef) ?: return "镜像引用格式无效：$imageRef"
    if (!UbuntuRootfsRegistry.isValidRootfsName(targetRootfsName)) {
      return "目标 rootfs 名称不合法：$targetRootfsName"
    }
    try {
      UbuntuNetworkPolicy.requireNetwork(context, "拉取镜像 $imageRef")
    } catch (e: IOException) {
      return e.message
    }
    synchronized(UbuntuFs.lock) {
      val appContext = context.applicationContext
      val linuxDir = UbuntuRootfsRegistry.linuxDir(appContext)
      val entries = UbuntuRootfsRegistry.listIn(linuxDir)
      val targetDir = File(linuxDir, targetRootfsName)
      if (targetDir.exists() ||
        entries.any {
          it.id == targetRootfsName ||
            File(it.path.ifBlank { File(linuxDir, it.id).absolutePath }).name == targetRootfsName
        }
      ) {
        return "目标 rootfs 已存在：$targetRootfsName"
      }
      val running = LinuxContainer.activeRunCount
      if (running > 0) {
        return "有 $running 条命令正在 Ubuntu 环境里执行，请等它们结束后再导入。"
      }
      val services =
        com.tom.rv2ide.ubuntu.UbuntuServiceManager
          .runningCount()
      if (services > 0) {
        return "有 $services 个 Ubuntu 服务正在运行，请先停止服务后再导入。"
      }
      val pluginServices =
        com.tom.rv2ide.ubuntu.PluginUbuntuServiceRegistry
          .runningCount()
      if (pluginServices > 0) {
        return "有 $pluginServices 个 Ubuntu 插件服务正在运行，请先在插件中停止服务或禁用相关插件后再导入。"
      }
      linuxDir.mkdirs()
      val free = UbuntuFs.freeSpace(linuxDir)
      if (free > 0L && free < MIN_FREE_BYTES) {
        return "存储空间不足（至少需要 ${UbuntuStorageManager.formatBytes(MIN_FREE_BYTES)}）。"
      }
      if (UbuntuStorageManager.isOverQuota(appContext, MIN_FREE_BYTES)) {
        return "存储空间超过配额，请先清理或调整配额后再导入镜像。"
      }
      val abi =
        LinuxContainer(appContext, null, targetRootfsName, UbuntuRuntimeOptions.noSeccomp(appContext))
          .ubuntuAbi
      val nano = System.nanoTime()
      val staging = File(linuxDir, ".oci-staging-$targetRootfsName-$nano")
      val tmpDir = File(linuxDir, ".oci-tmp-$targetRootfsName-$nano")
      val archive = File(linuxDir, ".oci-$targetRootfsName-$nano.tar.gz")
      var success = false
      try {
        if (!staging.mkdirs() || !tmpDir.mkdirs()) return "无法创建临时目录。"
        val client = RegistryClient(ref.registry, ref.repository)
        onOutput("$LABEL 拉取 ${ref.canonical}（$abi）")
        var manifestBytes = client.getManifestBytes(ref.reference, MANIFEST_ACCEPT)
        var manifestJson = parseJsonObject(manifestBytes) ?: return "镜像清单不是有效的 JSON。"
        if (manifestJson.has("manifests")) {
          onOutput("$LABEL 解析多架构清单…")
          val descriptor =
            selectManifestPlatform(String(manifestBytes, Charsets.UTF_8), abi)
              ?: return "镜像 $imageRef 不支持当前架构：$abi"
          onOutput(
            "$LABEL 选中平台 ${descriptor.os}/${descriptor.architecture}" +
              (if (descriptor.variant.isNotBlank()) "/${descriptor.variant}" else "") +
              "：${descriptor.digest.take(19)}…",
          )
          manifestBytes = client.getManifestBytes(descriptor.digest, SINGLE_MANIFEST_ACCEPT)
          if (!descriptor.digest.startsWith("sha256:")) {
            return "不支持的镜像清单摘要算法：${descriptor.digest}"
          }
          if (!verifyDigest(manifestBytes, descriptor.digest)) {
            return "镜像清单摘要校验失败：${descriptor.digest}"
          }
          manifestJson = parseJsonObject(manifestBytes) ?: return "镜像清单不是有效的 JSON。"
          if (manifestJson.has("manifests")) {
            return "镜像清单层级过深，暂不支持。"
          }
        }
        val layersArr = manifestJson.optJSONArray("layers") ?: return "镜像清单缺少 layers。"
        val layers = ArrayList<String>()
        for (i in 0 until layersArr.length()) {
          val o = layersArr.optJSONObject(i) ?: continue
          val digest = o.optString("digest", "")
          if (digest.isEmpty()) continue
          if (!digest.startsWith("sha256:")) {
            return "不支持的镜像层摘要算法：$digest"
          }
          layers += digest
        }
        if (layers.isEmpty()) return "镜像不包含任何层。"
        onOutput("$LABEL 共 ${layers.size} 个层。")
        val ops = AndroidFileOps()
        for ((index, digest) in layers.withIndex()) {
          onOutput("$LABEL 下载层 ${index + 1}/${layers.size}：${digest.take(19)}…")
          val layerFile = File(tmpDir, "layer-$index.tar")
          var lastLogged = -1
          client.downloadBlob(digest, layerFile) { done, total ->
            if (total > 0L) {
              val decile = ((done * 10) / total).toInt()
              if (decile != lastLogged && decile > 0) {
                lastLogged = decile
                onOutput("$LABEL   ${decile * 10}%（${UbuntuStorageManager.formatBytes(done)}）")
              }
            }
          }
          val actual = sha256OfFile(layerFile)
          val expected = digest.substringAfter("sha256:").lowercase(Locale.US)
          if (!actual.equals(expected, ignoreCase = true)) {
            return "层摘要校验失败：$digest"
          }
          onOutput("$LABEL 解压层 ${index + 1}/${layers.size}…")
          extractLayer(layerFile, staging, ops)
          layerFile.delete()
        }
        val detected = UbuntuRootfsRegistry.detectDistroVersion(staging)
        val markerContent =
          detected.second.takeIf { it.isNotBlank() && it != "unknown" } ?: UbuntuBase.VERSION
        runCatching { File(staging, ProotLayout.MARKER).writeText(markerContent) }
        onOutput("$LABEL 打包并安装到 $targetRootfsName…")
        RootfsArchive.pack(staging, archive, null)
        if (!archive.isFile || archive.length() <= 0L) return "打包 rootfs 失败。"
        val targetContainer =
          LinuxContainer(appContext, null, targetRootfsName, UbuntuRuntimeOptions.noSeccomp(appContext))
        val error =
          RootfsInstaller(targetContainer).installFromArchive(archive, null, { status ->
            onOutput("$LABEL $status")
          }, false)
        if (error != null) return "安装失败：$error"
        if (!File(targetDir, ProotLayout.MARKER).isFile) {
          runCatching { File(targetDir, ProotLayout.MARKER).writeText(markerContent) }
        }
        val entry =
          RootfsEntry(
            id = targetRootfsName,
            name = targetRootfsName,
            distro = detected.first,
            version = detected.second,
            path = targetDir.absolutePath,
            source = "oci:$imageRef",
            createdAt = System.currentTimeMillis(),
            marker = ProotLayout.MARKER,
          )
        if (!UbuntuRootfsRegistry.upsertIn(linuxDir, entry)) {
          return "注册 rootfs 失败。"
        }
        success = true
        onOutput("$LABEL 导入完成：$imageRef -> $targetRootfsName")
        return null
      } catch (e: Exception) {
        return "拉取失败：${e.message ?: e.javaClass.simpleName}"
      } finally {
        UbuntuFs.deleteTreeNoFollow(staging)
        UbuntuFs.deleteTreeNoFollow(tmpDir)
        archive.delete()
        if (!success) {
          runCatching { UbuntuFs.deleteTreeNoFollow(targetDir) }
        }
      }
    }
  }

  private fun parseJsonObject(bytes: ByteArray): JSONObject? = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()

  // ---------- 层解压 ----------

  private fun extractLayer(
    layerFile: File,
    dest: File,
    ops: FileOps,
  ) {
    val raw = BufferedInputStream(layerFile.inputStream(), BUFFER_SIZE)
    raw.mark(4)
    val b1 = raw.read()
    val b2 = raw.read()
    raw.reset()
    if (b1 < 0) {
      raw.close()
      throw IOException("镜像层为空。")
    }
    val isGzip = b1 == 0x1f && b2 == 0x8b
    if (!isGzip && b1 == 0x28 && b2 == 0xb5) {
      raw.close()
      throw IOException("暂不支持 zstd 压缩的镜像层。")
    }
    val source: InputStream = if (isGzip) GzipCompressorInputStream(raw, true) else raw
    val pendingDirModes = ArrayList<Pair<File, Int>>()
    val pendingLinks = ArrayList<Pair<File, String>>()
    val pendingHardlinks = ArrayList<Pair<File, String>>()
    TarArchiveInputStream(source).use { tar ->
      while (true) {
        val entry = tar.nextTarEntry ?: break
        val name = normalizeEntryPath(entry.name) ?: continue
        val base = name.substringAfterLast('/')
        if (base == ".wh..wh..opq" || base.startsWith(".wh.")) {
          applyWhiteout(dest, name)
          continue
        }
        val target = resolveSafe(dest, name) ?: continue
        when {
          entry.isDirectory -> {
            ensureParent(target)
            if (Files.isSymbolicLink(target.toPath()) || (target.exists() && !target.isDirectory)) {
              UbuntuFs.deleteTreeNoFollow(target)
            }
            target.mkdirs()
            pendingDirModes += target to (entry.mode or 0b111_000_000)
          }

          entry.isSymbolicLink -> {
            ensureParent(target)
            UbuntuFs.deleteTreeNoFollow(target)
            try {
              ops.symlink(entry.linkName, target)
            } catch (_: IOException) {
              pendingLinks += target to entry.linkName
            }
          }

          entry.isLink -> {
            ensureParent(target)
            UbuntuFs.deleteTreeNoFollow(target)
            val linkTarget = normalizeEntryPath(entry.linkName)
            val sourceFile = linkTarget?.let { resolveSafe(dest, it) }
            if (sourceFile != null && sourceFile.isFile && !Files.isSymbolicLink(sourceFile.toPath())) {
              try {
                ops.hardlink(sourceFile, target)
              } catch (_: IOException) {
                sourceFile.copyTo(target, overwrite = true)
                applyMode(target, entry.mode, ops)
              }
            } else {
              pendingHardlinks += target to entry.linkName
            }
          }

          else -> {
            ensureParent(target)
            UbuntuFs.deleteTreeNoFollow(target)
            target.outputStream().buffered(BUFFER_SIZE).use { out ->
              val buf = ByteArray(BUFFER_SIZE)
              while (true) {
                val read = tar.read(buf)
                if (read < 0) break
                if (read == 0) continue
                out.write(buf, 0, read)
              }
            }
            applyMode(target, entry.mode, ops)
          }
        }
      }
    }
    // 目录权限最后从深到浅设置，避免中途变成只读目录
    pendingDirModes.sortedByDescending { it.first.path.length }.forEach { (dir, mode) ->
      applyMode(dir, mode, ops)
    }
    // 硬链接目标可能在本层后面才出现
    for ((target, linkName) in pendingHardlinks) {
      val normalized = normalizeEntryPath(linkName) ?: continue
      val src = resolveSafe(dest, normalized) ?: continue
      if (src.isFile && !Files.isSymbolicLink(src.toPath())) {
        ensureParent(target)
        UbuntuFs.deleteTreeNoFollow(target)
        try {
          ops.hardlink(src, target)
        } catch (_: IOException) {
          src.copyTo(target, overwrite = true)
        }
      }
    }
    // 符号链接创建失败时的降级：复制目标文件内容
    for ((link, linkName) in pendingLinks) {
      val targetRel =
        if (linkName.startsWith("/")) {
          normalizeEntryPath(linkName)
        } else {
          val parentRel =
            link.parentFile
              ?.toRelativeString(dest)
              ?.replace('\\', '/')
              ?.takeIf { it != "." }
          normalizeEntryPath((if (parentRel != null) "$parentRel/" else "") + linkName)
        }
      val src = targetRel?.let { resolveSafe(dest, it) }
      if (src != null && src.isFile && src.length() > 0L) {
        UbuntuFs.deleteTreeNoFollow(link)
        ensureParent(link)
        runCatching { src.copyTo(link, overwrite = true) }
      }
    }
  }

  private fun ensureParent(target: File) {
    target.parentFile?.mkdirs()
  }

  /**
   * 把已归一化的相对路径解析到 [base] 内；解析过程中已存在的符号链接父目录会先解析，
   * 若逃出 [base] 则返回 null。目标本身是符号链接时不做解析（以便替换链接本身）。
   */
  private fun resolveSafe(
    base: File,
    relative: String,
  ): File? {
    val parts = relative.split('/').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    return try {
      val baseCanon = base.canonicalFile.toPath()
      var current = base
      for (i in 0 until parts.size - 1) {
        val next = File(current, parts[i])
        if (Files.isSymbolicLink(next.toPath())) {
          val resolved = next.canonicalFile
          if (!resolved.toPath().startsWith(baseCanon)) return null
          current = resolved
        } else {
          current = next
        }
      }
      val parentCanon = current.canonicalFile.toPath()
      if (!parentCanon.startsWith(baseCanon)) return null
      File(current, parts.last())
    } catch (_: IOException) {
      null
    }
  }

  private fun applyMode(
    file: File,
    mode: Int,
    ops: FileOps,
  ) {
    try {
      ops.chmod(file, mode and 0b111_111_111)
    } catch (_: IOException) {
      if (mode and 0b001_000_000 != 0) file.setExecutable(true, false)
      file.setReadable(true, false)
      if (mode and 0b010_000_000 != 0) file.setWritable(true, false)
    }
  }

  // ---------- HTTP Registry 客户端 ----------

  private class RegistryClient(
    private val registry: String,
    private val repository: String,
  ) {
    private val host: String =
      if (registry == "docker.io") "registry-1.docker.io" else registry
    private val scheme: String =
      run {
        val hostOnly = host.substringBefore(':')
        if (hostOnly == "localhost" ||
          hostOnly == "127.0.0.1" ||
          hostOnly == "10.0.2.2"
        ) {
          "http"
        } else {
          "https"
        }
      }
    private val baseUrl: String = "$scheme://$host"
    private var token: String? = null

    fun getManifestBytes(
      reference: String,
      accept: String,
    ): ByteArray {
      val url = "$baseUrl/v2/$repository/manifests/$reference"
      val conn = getWithAuth(url, accept)
      try {
        val code = conn.responseCode
        if (code !in 200..299) {
          val err = errorBody(conn)
          throw IOException("获取镜像清单失败：HTTP $code（$reference）" + if (err.isNotBlank()) "：${err.take(200)}" else "")
        }
        return conn.inputStream.use { it.readBytes() }
      } finally {
        conn.disconnect()
      }
    }

    fun downloadBlob(
      digest: String,
      dest: File,
      onProgress: (Long, Long) -> Unit,
    ) {
      val url = "$baseUrl/v2/$repository/blobs/$digest"
      val conn = getWithAuth(url, null)
      try {
        val code = conn.responseCode
        if (code !in 200..299) {
          throw IOException("下载镜像层失败：HTTP $code（${digest.take(19)}…）")
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
          FileOutputStream(dest).use { out ->
            val buffer = ByteArray(OciImagePuller.BUFFER_SIZE)
            var done = 0L
            var lastReport = 0L
            while (true) {
              val read = input.read(buffer)
              if (read < 0) break
              out.write(buffer, 0, read)
              done += read
              if (done - lastReport >= 8L * 1024 * 1024) {
                lastReport = done
                onProgress(done, total)
              }
            }
            onProgress(done, total)
          }
        }
      } finally {
        conn.disconnect()
      }
    }

    private fun ensureAuth() {
      if (token != null) return
      val conn = open("$baseUrl/v2/", null, "application/json")
      try {
        val code = conn.responseCode
        if (code == 401) {
          val challenge =
            OciImagePuller.parseBearerChallenge(conn.getHeaderField("WWW-Authenticate"))
          if (challenge != null) {
            val scope =
              challenge.scope?.takeIf { it.isNotBlank() } ?: "repository:$repository:pull"
            token = fetchToken(challenge.realm, challenge.service, scope)
          }
        }
      } finally {
        conn.disconnect()
      }
    }

    private fun getWithAuth(
      url: String,
      accept: String?,
    ): HttpURLConnection {
      ensureAuth()
      var conn = open(url, token, accept)
      if (conn.responseCode == 401) {
        val header = conn.getHeaderField("WWW-Authenticate")
        conn.disconnect()
        val challenge = OciImagePuller.parseBearerChallenge(header)
        if (challenge == null) {
          throw IOException("仓库要求认证，但未提供 Bearer 挑战（HTTP 401）")
        }
        val scope = challenge.scope?.takeIf { it.isNotBlank() } ?: "repository:$repository:pull"
        token = fetchToken(challenge.realm, challenge.service, scope)
        conn = open(url, token, accept)
        if (conn.responseCode == 401) {
          conn.disconnect()
          throw IOException("仓库认证失败：HTTP 401（$repository）")
        }
      }
      return conn
    }

    private fun fetchToken(
      realm: String,
      service: String?,
      scope: String,
    ): String {
      val glue = if (realm.contains('?')) "&" else "?"
      val query =
        buildString {
          if (!service.isNullOrBlank()) {
            append("service=").append(URLEncoder.encode(service, "UTF-8")).append("&")
          }
          append("scope=").append(URLEncoder.encode(scope, "UTF-8"))
        }
      val conn = open(realm + glue + query, null, "application/json")
      try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("获取仓库令牌失败：HTTP $code")
        val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val json =
          runCatching { JSONObject(body) }.getOrNull()
            ?: throw IOException("仓库令牌响应不是有效的 JSON")
        val value =
          json.optString("token", "").ifEmpty { json.optString("access_token", "") }
        if (value.isEmpty()) throw IOException("仓库令牌响应缺少 token")
        return value
      } finally {
        conn.disconnect()
      }
    }

    private fun open(
      url: String,
      bearer: String?,
      accept: String?,
    ): HttpURLConnection {
      var current = URL(url)
      var redirects = 0
      while (true) {
        val conn = current.openConnection() as HttpURLConnection
        conn.connectTimeout = OciImagePuller.CONNECT_TIMEOUT_MS
        conn.readTimeout = OciImagePuller.READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", UbuntuBase.USER_AGENT)
        if (bearer != null &&
          !bearer.isBlank() &&
          current.host.equals(host, ignoreCase = true)
        ) {
          conn.setRequestProperty("Authorization", "Bearer $bearer")
        }
        if (!accept.isNullOrBlank()) conn.setRequestProperty("Accept", accept)
        val code = conn.responseCode
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
          val location = conn.getHeaderField("Location")
          conn.disconnect()
          if (location.isNullOrBlank() || redirects >= 5) {
            throw IOException("重定向次数过多或缺少 Location（HTTP $code）")
          }
          current = URL(current, location)
          redirects++
          continue
        }
        return conn
      }
    }

    private fun errorBody(conn: HttpURLConnection): String =
      runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }
        .getOrNull()
        ?.trim()
        .orEmpty()
  }
}
