package com.tom.rv2ide.handlers.system.installer

import android.content.Context
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.IdeConfigurations.getCpuArchitecture
import com.tom.rv2ide.utils.Environment
import com.tom.rv2ide.utils.ReleaseAssets
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 只安装 ACS 的可选 ARM64 包，不替换 SDK 内任何已存在的版本。 */
internal object CMakeOptionalInstaller {
  const val VERSION = "4.5.1"
  private const val PACKAGE_MARKER = ".acs-cmake"
  private val lock = Mutex()

  fun isSupported(): Boolean = getCpuArchitecture() == "arm64-v8a"

  private fun target(sdk: File): File = File(sdk, "cmake/$VERSION")

  fun isManaged(version: String): Boolean =
      version == VERSION && isManagedDirectory(target(Environment.ANDROID_HOME))

  private fun isManagedDirectory(dir: File): Boolean =
      !Files.isSymbolicLink(dir.parentFile!!.toPath()) &&
          Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS) &&
          Files.isRegularFile(dir.resolve(PACKAGE_MARKER).toPath(), NOFOLLOW_LINKS)

  suspend fun install(context: Context, onOutput: (String) -> Unit): Boolean =
      withContext(Dispatchers.IO) {
        lock.withLock {
          val sdk = Environment.ANDROID_HOME
          val dir = target(sdk)
          if (!isSupported()) {
            onOutput(context.getString(R.string.cfg_unsupported_arch, getCpuArchitecture()))
            return@withLock false
          }
          if (Files.exists(dir.toPath(), NOFOLLOW_LINKS)) {
            // 已由本安装器完成则幂等；不声称别的 4.5.1 目录是本次装好的。
            onOutput(context.getString(R.string.cfg_cmake_already_present, VERSION))
            return@withLock isManagedDirectory(dir)
          }
          try {
            val caller = currentCoroutineContext()
            val asset = ReleaseAssets.CMAKE_451
            onOutput(context.getString(R.string.cfg_downloading_version, "CMake $VERSION"))
            val archive = ReleaseAssets.ensure(
                asset,
                File(context.cacheDir, asset.fileName),
                detailProgress(onOutput),
                { !caller.isActive })
            caller.ensureActive()
            onOutput(context.getString(R.string.cfg_extracting_version, "CMake $VERSION"))
            installCheckedArchive(sdk) { stage ->
              IPackageInstaller().extractXzArchive(archive.absolutePath, stage.absolutePath)
            }
            true
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            onOutput(e.message ?: e.javaClass.simpleName)
            false
          }
        }
      }

  /**
   * 把下载源给出的信息逐行送到安装日志：开始时一行（源、文件、大小、响应耗时），
   * 之后每 3 秒一行（已下载 / 总量、百分比、速度、剩余时间）。
   *
   * <p>此前这里传 null，界面上只有「正在下载 CMake 4.5.1…」一行，用户看不到
   * 文件多大、从哪来、多快、还要多久（实机验证时被用户点名「显示的步骤太少」）。
   */
  private fun detailProgress(onOutput: (String) -> Unit): ReleaseAssets.Progress {
    var startedAt = 0L
    var lastLineAt = 0L
    val sourceLine = StringBuilder()
    return object : ReleaseAssets.Progress {
      override fun onSource(host: String, fileName: String, total: Long, connectMs: Long) {
        sourceLine.setLength(0)
        sourceLine.append("  $fileName · ${ReleaseAssets.sizeText(total)} · 源：$host · 响应 ${connectMs}ms")
        onOutput(sourceLine.toString())
        // 换源/换片会重新从 0 计数，速度的计时也要跟着重置——否则把新源的进度摊到
        // 包含旧源失败等待的总时长上，速度与「剩余约」都会失真。
        startedAt = 0L
        lastLineAt = 0L
      }

      override fun onProgress(read: Long, total: Long) {
        val now = System.currentTimeMillis()
        if (startedAt == 0L) startedAt = now
        if (now - lastLineAt < 3000) return
        lastLineAt = now
        val elapsedSec = ((now - startedAt).coerceAtLeast(1)) / 1000.0
        val speed = read / elapsedSec
        val remain =
            if (total > 0 && speed > 0)
                " · 剩余约 ${ReleaseAssets.durationText(((total - read) / speed).toLong())}"
            else ""
        val percent = if (total > 0) " · ${read * 100 / total}%" else ""
        onOutput(
            "  已下载 ${ReleaseAssets.sizeText(read)}" +
                (if (total > 0) " / ${ReleaseAssets.sizeText(total)}" else "") +
                "$percent · ${ReleaseAssets.sizeText(speed.toLong())}/s$remain")
      }
    }
  }

  @OptIn(ExperimentalPathApi::class)
  suspend fun uninstall(): Boolean = withContext(Dispatchers.IO) {
    lock.withLock {
      val dir = target(Environment.ANDROID_HOME)
      if (!isManagedDirectory(dir)) return@withLock false
      try {
        dir.toPath().deleteRecursively()
        true
      } catch (_: IOException) {
        false
      }
    }
  }

  /** [extract] 只接受经过固定 SHA-256 校验的包；在版本目录外完成解包与试跑。 */
  @OptIn(ExperimentalPathApi::class)
  internal suspend fun installCheckedArchive(sdk: File, extract: (File) -> Unit) {
    val dir = target(sdk)
    if (Files.exists(dir.toPath(), NOFOLLOW_LINKS)) {
      throw IOException("CMake $VERSION 已存在：$dir")
    }
    val parent = dir.parentFile!!
    if ((!parent.isDirectory && !parent.mkdirs()) || Files.isSymbolicLink(parent.toPath())) {
      throw IOException("不可写入 CMake 目录：$parent")
    }
    val stage = Files.createTempDirectory(sdk.toPath(), ".acs-cmake-")
    try {
      extract(stage.toFile())
      currentCoroutineContext().ensureActive()
      val unpacked = stage.resolve(VERSION).toFile()
      if (stage.toFile().list()?.singleOrNull() != VERSION ||
          !Files.isDirectory(unpacked.toPath(), NOFOLLOW_LINKS)) {
        throw IOException("CMake 包缺少唯一顶层目录 $VERSION")
      }
      val properties = Properties()
      unpacked.resolve("source.properties").inputStream().use { properties.load(it) }
      if (properties.getProperty("Pkg.Revision") != VERSION ||
          !unpacked.resolve("share/cmake-4.5/Modules/CMakeDetermineSystem.cmake").isFile) {
        throw IOException("CMake 包版本或模块目录不正确")
      }
      checkVersion(unpacked.resolve("bin/cmake"), "cmake version $VERSION")
      checkVersion(unpacked.resolve("bin/ninja"), "1.13.2")
      Files.createFile(unpacked.resolve(PACKAGE_MARKER).toPath())
      currentCoroutineContext().ensureActive()
      // 暂存与目标同一文件系统；不传 REPLACE_EXISTING，保留可能已存在的安装。
      Files.move(unpacked.toPath(), dir.toPath())
    } finally {
      stage.deleteRecursively()
    }
  }

  private fun checkVersion(binary: File, expected: String) {
    if (!binary.isFile || !binary.canExecute()) throw IOException("不可执行：${binary.name}")
    val process = ProcessBuilder(binary.absolutePath, "--version").redirectErrorStream(true).start()
    try {
      val finished = process.waitFor(10, TimeUnit.SECONDS)
      if (!finished || process.exitValue() != 0 ||
          process.inputStream.bufferedReader().use { it.readLine() } != expected) {
        throw IOException("${binary.name} 试跑失败或版本不符（期望 $expected）")
      }
    } finally {
      if (process.isAlive) process.destroyForcibly()
      process.inputStream.close()
      process.errorStream.close()
      process.outputStream.close()
    }
  }
}
