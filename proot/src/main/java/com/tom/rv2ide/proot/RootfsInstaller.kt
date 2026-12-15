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

package com.tom.rv2ide.proot

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Ubuntu rootfs 的下载与安装。
 *
 * <p>rootfs 在运行时下载而不是打包进 APK：压缩包有三十多 MB，而大多数用户用不到它。
 *
 * <p>安装分三步，每一步都可以单独使用：
 * <ol>
 *   <li>[install]：依次尝试各个来源下载，校验 sha256，然后交给 [installFromArchive]
 *   <li>[installFromArchive]：解压到临时目录、写入初始配置、原子改名为正式目录。
 *       自己有下载器的调用方（例如 IDE 复用统一的镜像下载）下载完之后直接调用它
 *   <li>[uninstall]：删除 rootfs
 * </ol>
 */
class RootfsInstaller(private val container: LinuxContainer) {

  /** 下载进度。`total` 不大于 0 表示服务器没有给出文件长度。 */
  fun interface ProgressListener {
    fun onProgress(downloaded: Long, total: Long)
  }

  /**
   * 一个下载来源。
   *
   * @param url 压缩包地址
   * @param sha256 期望的 sha256。下载来的内容对不上就不落位
   * @param aptMirrorHost 下载成功后写进容器软件源的镜像站主机名。为 null 时保留镜像自带的软件源
   */
  data class Source(val url: String, val sha256: String, val aptMirrorHost: String? = null)

  companion object {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 60_000

    /** Ubuntu cdimage 上的三个国内镜像，每个镜像同时作为 apt 软件源。 */
    fun cdimageSources(abi: String): List<Source> =
        UbuntuBase.CDIMAGE_MIRRORS.zip(UbuntuBase.cdimageUrls(abi)).map { (mirror, url) ->
          Source(url = url, sha256 = UbuntuBase.sha256(abi), aptMirrorHost = hostOf(mirror))
        }

    fun hostOf(url: String): String = url.substringAfter("//").substringBefore("/")

    fun sha256(file: File): String {
      val digest = MessageDigest.getInstance("SHA-256")
      file.inputStream().buffered(64 * 1024).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) {
            break
          }
          digest.update(buffer, 0, read)
        }
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 校验解压后的目录是否是可用的 rootfs。
     *
     * @param validateUbuntuLayout 为 true 时按 Ubuntu base 的约定要求 `usr/bin` 目录且
     *   `bin` 是指向它的符号链接；为 false 时（OCI/导入的其他发行版）放宽为只要存在
     *   `usr/bin` 或 `usr` 目录即可
     */
    fun validateStagingLayout(staging: File, validateUbuntuLayout: Boolean = true): Boolean {
      return if (validateUbuntuLayout) {
        // 同时检查 /bin 这个符号链接是否建了出来：只看 usr/bin 会漏掉「文件都解出来了但
        // 符号链接没有保留」的情况，那种 rootfs 起来后所有命令都找不到。
        val binLinkKept =
            runCatching { Files.isSymbolicLink(File(staging, "bin").toPath()) }.getOrDefault(false)
        File(staging, "usr/bin").isDirectory && binLinkKept
      } else {
        File(staging, "usr/bin").isDirectory || File(staging, "usr").isDirectory
      }
    }

    /**
     * 递归删除目录树，不跟随符号链接（符号链接只删除链接本身，不碰它指向的文件）。
     *
     * <p>`File.deleteRecursively()` 会沿目录符号链接进入目标目录删除真实文件，清理
     * rootfs 时可能误删宿主其他位置的数据，因此这里用 NIO 的 no-follow 遍历。
     *
     * @return 全部条目都删除成功时为 true
     */
    @JvmStatic
    fun deleteTreeNoFollow(file: File): Boolean {
      val path = file.toPath()
      if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        return true
      }
      var ok = true
      try {
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
              override fun preVisitDirectory(
                  dir: Path,
                  attrs: BasicFileAttributes,
              ): FileVisitResult {
                val f = dir.toFile()
                if (!f.canRead() || !f.canWrite() || !f.canExecute()) {
                  runCatching {
                    f.setReadable(true, true)
                    f.setWritable(true, true)
                    f.setExecutable(true, true)
                  }
                }
                return FileVisitResult.CONTINUE
              }

              override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                try {
                  Files.deleteIfExists(file)
                } catch (e: IOException) {
                  runCatching { file.toFile().setWritable(true, true) }
                  try {
                    Files.deleteIfExists(file)
                  } catch (retry: IOException) {
                    ok = false
                  }
                }
                return FileVisitResult.CONTINUE
              }

              override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                try {
                  Files.deleteIfExists(file)
                } catch (e: IOException) {
                  ok = false
                }
                return FileVisitResult.CONTINUE
              }

              override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) {
                  ok = false
                }
                try {
                  Files.deleteIfExists(dir)
                } catch (e: IOException) {
                  runCatching { dir.toFile().setWritable(true, true) }
                  try {
                    Files.deleteIfExists(dir)
                  } catch (retry: IOException) {
                    ok = false
                  }
                }
                return FileVisitResult.CONTINUE
              }
            })
      } catch (e: IOException) {
        ok = false
      }
      return ok
    }
  }

  private val archiveFile = File(container.rootfsDir, "${container.rootfsName}.tar.gz")
  private val staging = File(container.rootfsDir, "${container.rootfsName}-staging")

  /**
   * 下载并安装 rootfs。
   *
   * @param sources 候选来源，按顺序尝试。默认是 Ubuntu cdimage 的三个国内镜像
   * @return 成功时为 null；失败时是各来源的失败原因
   */
  fun install(
      sources: List<Source> = cdimageSources(container.ubuntuAbi),
      onProgress: ProgressListener = ProgressListener { _, _ -> },
      onStatus: (String) -> Unit = {},
  ): String? {
    val failures = ArrayList<String>()
    for (source in sources) {
      val host = hostOf(source.url)
      onStatus("下载 $host…")
      try {
        download(source.url, archiveFile, onProgress)
      } catch (e: IOException) {
        failures += "$host：${e.message ?: e.javaClass.simpleName}"
        archiveFile.delete()
        continue
      }
      onStatus("校验…")
      val actual = runCatching { sha256(archiveFile) }.getOrDefault("")
      if (actual != source.sha256) {
        failures += "$host：sha256 不一致（得到 ${actual.take(12)}…）"
        archiveFile.delete()
        continue
      }
      val error = installFromArchive(archiveFile, source.aptMirrorHost, onStatus)
      archiveFile.delete()
      return error?.let { "$host：$it" }
    }
    return if (failures.isEmpty()) "没有可用的下载来源。" else failures.joinToString("\n")
  }

  /**
   * 把已经下载好的压缩包安装成 rootfs。
   *
   * <p>先解压到临时目录，全部完成后再原子改名为正式目录。直接往正式目录里写的话，
   * 中途失败（空间不足、进程被杀）会留下一个「有文件但不完整」的目录，之后每次进
   * 容器都失败，而且看不出原因。
   *
   * @return 成功时为 null；失败时是原因
   */
  fun installFromArchive(
      archive: File,
      aptMirrorHost: String?,
      onStatus: (String) -> Unit = {},
  ): String? = installFromArchive(archive, aptMirrorHost, onStatus, validateUbuntuLayout = true)

  /**
   * 把已经下载好的压缩包安装成当前容器对应的 rootfs。
   *
   * <p>只替换目标 rootfs 自身，不动 `linuxDir` 下的其他 rootfs（多 rootfs 并存）。
   *
   * @param validateUbuntuLayout true 时要求 Ubuntu 布局（`usr/bin` + `bin` 符号链接）；
   *   false 时用于 OCI 或导入的其他发行版，只要求存在 `usr/bin` 或 `usr`
   * @return 成功时为 null；失败时是原因
   */
  fun installFromArchive(
      archive: File,
      aptMirrorHost: String?,
      onStatus: (String) -> Unit = {},
      validateUbuntuLayout: Boolean = true,
  ): String? {
    val target = container.rootfs
    deleteTreeNoFollow(staging)
    if (!staging.mkdirs()) {
      return "无法创建解压目录。"
    }
    try {
      RootfsExtractor.extract(archive, staging, AndroidFileOps()) { entries, _ ->
        onStatus("解压中：已解出 $entries 个文件")
      }
    } catch (e: Exception) {
      deleteTreeNoFollow(staging)
      return "解压失败：${e.message ?: e.javaClass.simpleName}"
    }
    if (!validateStagingLayout(staging, validateUbuntuLayout)) {
      deleteTreeNoFollow(staging)
      return "解压结果不完整，不是可用的 Ubuntu 系统镜像。"
    }
    onStatus("写入初始配置…")
    initialize(staging, aptMirrorHost)

    val error = replaceTargetRootfs(target, staging)
    if (error != null) {
      deleteTreeNoFollow(staging)
      return error
    }
    onStatus("完成")
    return null
  }

  /**
   * 用已初始化的 [staging] 替换 [target]，失败时尽量保留旧目录。
   *
   * <p>先把旧目录改名到备份位置，再把 staging 改名为正式目录，最后删除备份；这样
   * 换目录的窗口期最小，且不会清掉其他 rootfs 目录。
   */
  private fun replaceTargetRootfs(target: File, staging: File): String? {
    val parent = target.parentFile ?: return "安装目录不存在。"
    val targetPath = target.toPath()
    val hadTarget = Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)
    val backup = File(parent, ".${target.name}.old-${System.nanoTime()}")
    var backedUp = false
    if (hadTarget) {
      if (target.renameTo(backup)) {
        backedUp = true
      } else {
        return "无法备份旧安装目录，已中止替换。"
      }
    }
    if (!staging.renameTo(target)) {
      if (backedUp) {
        if (!backup.renameTo(target)) {
          return "安装目录改名失败，旧目录备份在：${backup.absolutePath}"
        }
      }
      return "安装目录改名失败。"
    }
    if (backedUp) {
      deleteTreeNoFollow(backup)
    }
    return null
  }

  /** 卸载：只删除当前 rootfs 以及它的下载和解压残留，其他 rootfs 保持不变。 */
  fun uninstall() {
    deleteTreeNoFollow(container.rootfs)
    deleteTreeNoFollow(staging)
    deleteTreeNoFollow(archiveFile)
  }

  /**
   * 写入让容器可以联网并使用国内软件源的初始配置。全部在宿主侧完成，不联网。
   *
   * <p>这些配置互相依赖，任何一项缺失都会让第一次 `apt-get install` 失败：没有域名解析
   * 就连不上软件源；没有 CA 根证书就不能用 https，而装证书包本身又要联网。
   */
  private fun initialize(rootfs: File, aptMirrorHost: String?) {
    // /etc/resolv.conf 在镜像里是指向 systemd-resolved 的软链，proot 下不可用，必须整个替换。
    val resolv = File(rootfs, "etc/resolv.conf")
    resolv.delete()
    resolv.parentFile?.mkdirs()
    resolv.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\n")

    val hosts = File(rootfs, "etc/hosts")
    if (!hosts.isFile) {
      hosts.writeText("127.0.0.1\tlocalhost\n::1\t\tip6-localhost ip6-loopback\n")
    }

    val aptConfDir = File(rootfs, "etc/apt/apt.conf.d")
    aptConfDir.mkdirs()
    File(aptConfDir, "99-acs-network").writeText(ContainerScripts.APT_NET_CONF)

    val codename = osReleaseCodename(rootfs)
    if (aptMirrorHost != null && codename != null) {
      val signedBy = File(rootfs, "usr/share/keyrings/ubuntu-archive-keyring.gpg").isFile
      val sourcesDir = File(rootfs, "etc/apt/sources.list.d")
      sourcesDir.mkdirs()
      File(rootfs, "etc/apt/sources.list").delete()
      File(sourcesDir, "ubuntu.sources").writeText(ContainerScripts.aptSources(aptMirrorHost, codename, signedBy))
    }

    File(rootfs, ProotLayout.MARKER).writeText(UbuntuBase.VERSION)
  }

  /** 读 `/usr/lib/os-release` 里的发行版代号（例如 `resolute`）。 */
  private fun osReleaseCodename(rootfs: File): String? {
    val candidates = listOf(File(rootfs, "usr/lib/os-release"), File(rootfs, "etc/os-release"))
    for (file in candidates) {
      val text = runCatching { file.readText() }.getOrNull() ?: continue
      text.lineSequence().forEach { line ->
        val value = line.removePrefix("VERSION_CODENAME=").trim().removeSurrounding("\"")
        if (line.startsWith("VERSION_CODENAME=") && value.isNotEmpty()) {
          return value
        }
      }
    }
    return null
  }

  private fun download(url: String, dest: File, onProgress: ProgressListener) {
    val connection =
        (URL(url).openConnection() as HttpURLConnection).apply {
          connectTimeout = CONNECT_TIMEOUT_MS
          readTimeout = READ_TIMEOUT_MS
          // 不带自报身份的 UA 会被部分镜像拒绝（返回 403）。
          setRequestProperty("User-Agent", UbuntuBase.USER_AGENT)
          instanceFollowRedirects = true
        }
    try {
      if (connection.responseCode !in 200..299) {
        throw IOException("HTTP ${connection.responseCode}")
      }
      val total = connection.contentLengthLong
      var downloaded = 0L
      var lastReport = 0L
      connection.inputStream.use { input ->
        dest.outputStream().buffered().use { output ->
          val buffer = ByteArray(64 * 1024)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) {
              break
            }
            output.write(buffer, 0, read)
            downloaded += read
            // 每 512KB 报一次：每个数据块都回调会让界面每秒刷新上百次。
            if (downloaded - lastReport >= 512 * 1024) {
              onProgress.onProgress(downloaded, total)
              lastReport = downloaded
            }
          }
        }
      }
      onProgress.onProgress(downloaded, total)
    } finally {
      connection.disconnect()
    }
  }
}
