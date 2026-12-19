package com.tom.rv2ide.services.localmodel.assets

import com.tom.rv2ide.ai.protocol.AppProxy
import com.tom.rv2ide.ai.protocol.ModelCancellationToken
import com.tom.rv2ide.ai.protocol.UrlPolicy
import com.tom.rv2ide.services.localmodel.contract.localModelSha256
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Comparator
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

internal class LocalModelFiles(
    private val root: File,
    private val open: (URI) -> HttpURLConnection = ::openHttps,
) {
  private fun modelFile(asset: LocalModelAsset) = File(root, "${asset.target.sha256}.gguf")
  private fun partialFile(asset: LocalModelAsset) = File(root, "${asset.target.sha256}.part")
  private fun resumeFile(asset: LocalModelAsset) = File(root, "${asset.target.sha256}.resume")
  private fun bundleDirectory(asset: LocalModelAsset) = File(root, asset.target.id)

  fun installed(asset: LocalModelAsset): Boolean = asset.bundle?.let { bundleInstalled(asset, it) }
      ?: validLength(modelFile(asset), asset.bytes)

  fun remaining(asset: LocalModelAsset, includeInstalled: Boolean = true): Long {
    asset.bundle?.let { bundle ->
      val directory = bundleDirectory(asset)
      return bundle.files.sumOf { entry ->
        if (includeInstalled && validLength(File(directory, entry.path), entry.bytes)) 0L
        else entry.bytes - partialLength(File(directory, "${entry.path}.part"), entry.bytes)
      }
    }
    if (includeInstalled && installed(asset)) return 0
    val part = partialFile(asset)
    return asset.bytes - partialLength(part, asset.bytes)
  }

  // 真正启动前再次核对，不将文件存在或文件名当作验证记录。
  fun verified(asset: LocalModelAsset, cancelled: () -> Boolean): File? = asset.bundle?.let { bundle ->
    val directory = bundleDirectory(asset)
    directory.takeIf {
      bundle.files.all { entry ->
        val file = File(directory, entry.path)
        validLength(file, entry.bytes) && localModelSha256(file, cancelled) == entry.sha256
      }
    }
  } ?: modelFile(asset).takeIf { validModel(it, asset, cancelled) }

  private fun bundleInstalled(asset: LocalModelAsset, bundle: LocalModelBundle): Boolean {
    val directory = bundleDirectory(asset)
    return bundle.files.all { validLength(File(directory, it.path), it.bytes) }
  }

  private fun partialLength(part: File, size: Long): Long =
      if (Files.isRegularFile(part.toPath(), NOFOLLOW_LINKS)) part.length().takeIf { it <= size } ?: 0L else 0L

  /** 部分存储（如 FUSE）不支持 ATOMIC_MOVE；失败时退化为普通替换。 */
  private fun moveAtomically(source: File, target: File) {
    try {
      Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
      Files.move(source.toPath(), target.toPath(), REPLACE_EXISTING)
    }
  }

  @Synchronized
  fun delete(asset: LocalModelAsset) {
    asset.bundle?.let { bundle ->
      val directory = bundleDirectory(asset)
      if (!directory.exists()) return
      Files.walk(directory.toPath()).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
      }
      return
    }
    Files.deleteIfExists(modelFile(asset).toPath())
    Files.deleteIfExists(partialFile(asset).toPath())
    Files.deleteIfExists(resumeFile(asset).toPath())
    Files.deleteIfExists(File(root, "${asset.target.sha256}.resume.tmp").toPath())
  }

  @Synchronized
  fun download(
      asset: LocalModelAsset,
      cancellation: ModelCancellationToken,
      permittedNetwork: () -> Boolean,
      progress: (Long, Long) -> Unit,
  ): File {
    asset.bundle?.let { return downloadBundle(asset, it, cancellation, permittedNetwork, progress) }
    verified(asset, cancellation::isCancelled)?.let { return it }
    if (!root.mkdirs() && !root.isDirectory) throw IOException("无法创建本地模型目录。")
    val part = partialFile(asset)
    val meta = resumeFile(asset)
    if (!Files.isRegularFile(part.toPath(), NOFOLLOW_LINKS) || part.length() > asset.bytes) {
      Files.deleteIfExists(part.toPath())
      Files.deleteIfExists(meta.toPath())
    }
    val connection = AtomicReference<HttpURLConnection>()
    val disconnect = Runnable { runCatching { connection.getAndSet(null)?.disconnect() } }
    cancellation.onCancel(disconnect)
    try {
      for (source in asset.sources()) {
        if (cancellation.isCancelled) throw CancellationException()
        try {
          var restarted = false
          while (part.length() < asset.bytes) {
            if (!transfer(source, part, meta, asset.bytes, cancellation, permittedNetwork, progress, connection)) {
              if (restarted) throw IOException("模型源反复要求重置续传。")
              restarted = true
              progress(0, asset.bytes)
            }
          }
        } catch (_: IOException) {
          checkTransfer(cancellation, permittedNetwork)
          if (part.length() == asset.bytes) {
            Files.deleteIfExists(part.toPath())
            Files.deleteIfExists(meta.toPath())
          }
          continue
        }
        if (!validModel(part, asset, cancellation::isCancelled)) {
          Files.deleteIfExists(part.toPath())
          Files.deleteIfExists(meta.toPath())
          // 整包校验失败必须告知用户，不能借换源再消耗一次整包流量。
          throw IOException("模型校验失败，损坏的下载已清除，请重试。")
        }
        if (cancellation.isCancelled) throw CancellationException()
        moveAtomically(part, modelFile(asset))
        Files.deleteIfExists(meta.toPath())
        return modelFile(asset)
      }
      throw IOException("模型下载中断，可保留进度重试。")
    } finally {
      cancellation.removeOnCancel(disconnect)
    }
  }

  /** 目录式资产：逐文件续传与校验，进度按整包累计；已完成文件不会再下第二遍。 */
  private fun downloadBundle(
      asset: LocalModelAsset,
      bundle: LocalModelBundle,
      cancellation: ModelCancellationToken,
      permittedNetwork: () -> Boolean,
      progress: (Long, Long) -> Unit,
  ): File {
    verified(asset, cancellation::isCancelled)?.let { return it }
    val directory = bundleDirectory(asset)
    if (!directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建本地模型目录。")
    val connection = AtomicReference<HttpURLConnection>()
    val disconnect = Runnable { runCatching { connection.getAndSet(null)?.disconnect() } }
    cancellation.onCancel(disconnect)
    val total = asset.bytes
    var completed = 0L
    try {
      for (entry in bundle.files) {
        if (cancellation.isCancelled) throw CancellationException()
        val destination = File(directory, entry.path)
        val part = File(directory, "${entry.path}.part")
        val meta = File(directory, "${entry.path}.resume")
        requireNotNull(part.parentFile).mkdirs()
        if (validLength(destination, entry.bytes)) {
          if (localModelSha256(destination, cancellation::isCancelled) == entry.sha256) {
            completed += entry.bytes
            progress(completed, total)
            continue
          }
          // 已落盘文件内容不符：清掉重下，不影响其它文件的续传进度。
          Files.deleteIfExists(destination.toPath())
        }
        if (!Files.isRegularFile(part.toPath(), NOFOLLOW_LINKS) || part.length() > entry.bytes) {
          Files.deleteIfExists(part.toPath())
          Files.deleteIfExists(meta.toPath())
        }
        var lastError: IOException? = null
        var downloaded = false
        for (source in bundle.sources(entry)) {
          if (cancellation.isCancelled) throw CancellationException()
          try {
            var restarted = false
            while (part.length() < entry.bytes) {
              if (cancellation.isCancelled) throw CancellationException()
              val base = completed
              val moved = runCatching {
                transfer(source, part, meta, entry.bytes, cancellation, permittedNetwork,
                    { received, _ -> progress(base + received, total) }, connection)
              }.getOrElse { error ->
                checkTransfer(cancellation, permittedNetwork)
                if (part.length() == entry.bytes) {
                  Files.deleteIfExists(part.toPath())
                  Files.deleteIfExists(meta.toPath())
                }
                throw error as? IOException ?: IOException(error)
              }
              if (!moved) {
                if (restarted) throw IOException("模型源反复要求重置续传。")
                restarted = true
                progress(completed, total)
              }
            }
            downloaded = true
            break
          } catch (error: IOException) {
            // 换源时保留 .part 续传进度；整包校验仍在所有源都失败后单独处理。
            checkTransfer(cancellation, permittedNetwork)
            lastError = error
          }
        }
        if (!downloaded) throw IOException("模型文件 ${entry.path} 下载中断，可保留进度重试。", lastError)
        if (localModelSha256(part, cancellation::isCancelled) != entry.sha256) {
          Files.deleteIfExists(part.toPath())
          Files.deleteIfExists(meta.toPath())
          throw IOException("模型文件 ${entry.path} 校验失败，损坏的下载已清除，请重试。")
        }
        if (cancellation.isCancelled) throw CancellationException()
        moveAtomically(part, destination)
        Files.deleteIfExists(meta.toPath())
        completed += entry.bytes
        progress(completed, total)
      }
      return directory
    } finally {
      cancellation.removeOnCancel(disconnect)
    }
  }

  private fun transfer(
      source: URI, part: File, meta: File, size: Long, cancellation: ModelCancellationToken,
      permittedNetwork: () -> Boolean, progress: (Long, Long) -> Unit,
      connection: AtomicReference<HttpURLConnection>,
  ): Boolean {
    var offset = part.length()
    val sourceId = source.toASCIIString()
    val identity = "1\n$size\n$sourceId\n"
    val oldTag = if (Files.isRegularFile(meta.toPath(), NOFOLLOW_LINKS) && meta.length() <= 4096) {
      val saved = meta.readText()
      saved.takeIf { it.startsWith(identity) }?.substring(identity.length)?.takeIf(::strongEtag)
    } else null
    var uri = source
    for (hop in 0..5) {
      checkTransfer(cancellation, permittedNetwork)
      val http = open(uri)
      connection.set(http)
      try {
        checkTransfer(cancellation, permittedNetwork)
        http.instanceFollowRedirects = false
        http.connectTimeout = 12_000
        http.readTimeout = 20_000
        http.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) {
          http.setRequestProperty("Range", "bytes=$offset-")
          if (oldTag != null) http.setRequestProperty("If-Range", oldTag)
        }
        val status = http.responseCode
        checkTransfer(cancellation, permittedNetwork)
        if (status in setOf(301, 302, 303, 307, 308)) {
          val location = http.getHeaderField("Location") ?: throw IOException("下载重定向缺少地址。")
          uri = try { uri.resolve(location) } catch (_: IllegalArgumentException) {
            throw IOException("下载重定向地址无效。")
          }
          continue
        }
        val newTag = http.getHeaderField("ETag")?.takeIf(::strongEtag)
        if (status == 416) {
          Files.deleteIfExists(part.toPath())
          Files.deleteIfExists(meta.toPath())
          if (offset == 0L) throw IOException("模型源拒绝新请求。")
          return false
        }
        val wireSize = http.getHeaderField("Content-Length")?.let {
          it.toLongOrNull() ?: throw IOException("模型源返回了无效的长度。")
        }
        val encoding = http.contentEncoding
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
          throw IOException("模型源对字节流进行了压缩。")
        }
        val count = when (status) {
          200 -> size.also { offset = 0 }
          206 -> {
            if (oldTag != null && newTag != null && oldTag != newTag) {
              Files.deleteIfExists(part.toPath())
              Files.deleteIfExists(meta.toPath())
              return false
            }
            rangeLength(http.getHeaderField("Content-Range"), offset, size)
                ?: throw IOException("模型源返回了不匹配的续传范围。")
          }
          else -> throw IOException("模型下载 HTTP $status")
        }
        if (wireSize != null && wireSize != count) throw IOException("模型源返回的长度不一致。")
        // 如果同源 206 省略 ETag，保留仍适用的 If-Range 校验器。
        val tag = newTag ?: oldTag?.takeIf { status == 206 }
        FileOutputStream(part, offset > 0).use { output ->
          val tempMeta = File(meta.parentFile, "${meta.name}.tmp")
          Files.deleteIfExists(tempMeta.toPath())
          tempMeta.writeText(identity + tag.orEmpty())
          moveAtomically(tempMeta, meta)
          http.inputStream.use { input ->
            val buffer = ByteArray(128 * 1024)
            var written = 0L
            var lastReport = 0L
            try {
              while (written < count) {
                checkTransfer(cancellation, permittedNetwork)
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), count - written).toInt())
                if (n < 0) throw IOException("模型文件传输不完整。")
                output.write(buffer, 0, n)
                written += n
                val now = System.nanoTime()
                if (now - lastReport > 250_000_000L || written == count) {
                  progress(offset + written, size)
                  lastReport = now
                }
              }
              checkTransfer(cancellation, permittedNetwork)
              if (wireSize == null && input.read() != -1) {
                throw IOException("模型源返回了超长的响应。")
              }
            } catch (error: IOException) {
              // 完整区段之后才报错时撤回本段，不能把未经接受的区段当成续传起点。
              if (written == count && !cancellation.isCancelled) output.channel.truncate(offset)
              throw error
            } finally {
              output.fd.sync()
            }
          }
        }
        return true
      } finally {
        connection.compareAndSet(http, null)
        http.disconnect()
      }
    }
    throw IOException("模型源重定向次数超限。")
  }

  private fun validModel(file: File, asset: LocalModelAsset, cancelled: () -> Boolean): Boolean =
      validLength(file, asset.bytes) && DataInputStream(file.inputStream()).use { it.readInt() == GGUF } &&
          localModelSha256(file, cancelled) == asset.target.sha256

  companion object {
    private const val GGUF = 0x47475546
    private val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")

    internal fun rangeLength(header: String?, offset: Long, total: Long): Long? {
      val match = header?.let(range::matchEntire) ?: return null
      val start = match.groupValues[1].toLongOrNull() ?: return null
      val end = match.groupValues[2].toLongOrNull() ?: return null
      val length = match.groupValues[3].toLongOrNull() ?: return null
      return if (start == offset && length == total && end >= start && end < total) end - start + 1 else null
    }

    internal fun allowedSource(uri: URI): Boolean {
      val host = uri.host?.lowercase(Locale.ROOT) ?: return false
      return uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
          (host == "huggingface.co" || host.endsWith(".hf.co") || host.endsWith(".huggingface.co") ||
              host == "hf-mirror.com" || host.endsWith(".hf-mirror.com") ||
              host == "modelscope.cn" || host.endsWith(".modelscope.cn"))
    }

    internal fun openHttps(uri: URI): HttpURLConnection {
      if (!allowedSource(uri)) throw IOException("模型文件来源不在允许范围内。")
      val url = URI(UrlPolicy.requireHttpOrLocalCleartextUrl(uri.toASCIIString(), "Model download")).toURL()
      return url.openConnection(AppProxy.proxyFor(url.host)) as HttpURLConnection
    }

    private fun validLength(file: File, size: Long) =
        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() == size

    private fun strongEtag(value: String) = value.length in 2..1024 && value.first() == '"' &&
        value.last() == '"' && value.none { it == '\r' || it == '\n' }

    private fun checkTransfer(token: ModelCancellationToken, permittedNetwork: () -> Boolean) {
      if (token.isCancelled) throw CancellationException()
      if (!permittedNetwork()) throw CancellationException("当前网络需要确认，已保留下载进度。")
    }
  }
}
