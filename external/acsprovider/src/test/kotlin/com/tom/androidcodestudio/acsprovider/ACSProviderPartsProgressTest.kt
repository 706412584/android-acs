/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.androidcodestudio.acsprovider

import com.tom.androidcodestudio.acsprovider.models.PackageEntry
import com.tom.androidcodestudio.acsprovider.utils.DownloadCallback
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 分卷下载的进度回调：必须按**整体**（跨卷累计）上报，而不是每卷各自从 0 数。
 *
 * <p>回归审查发现（2026-12-11）：`downloadParts` 旧实现给每卷传 `callback = null`，
 * 下载期间的进度一个字节都不会发——SDK 管理器装 NDK（180MB 分卷）时界面只有一行
 * 「从镜像下载…」干等到完成。折算与卷完成兜底都要钉住。
 *
 * <p>downloadFile 与 contentLengthOf 都被替换成假实现（写文件 + 逐块回调 /
 * 查表返回大小），不发真网络请求——`example.invalid` 只是 URL 形态占位，测试
 * 完全离线。两个用例分别覆盖「HEAD 失败」与「HEAD 拿到大小」的分母来源。
 */
class ACSProviderPartsProgressTest {

  @Rule @JvmField val temp = TemporaryFolder()

  private data class Downloaded(val url: String, val file: File)

  /** 假 downloadFile：写 9KB 卷文件并按 3KB 块回调 onProgress（DownloadCallback 是接口，不能尾 lambda）。 */
  private class FakeProvider(
      dir: File,
      /** HEAD 拿到的各卷大小；null = HEAD 失败（真实网络被 stub 掉，测试完全离线）。 */
      private val headSizes: Map<String, Long>? = null,
  ) : ACSProvider(dir, dir, false) {
    val downloads = mutableListOf<Downloaded>()

    /** 覆盖为离线 stub：测试不发任何真网络请求。 */
    override fun contentLengthOf(url: String): Long? = headSizes?.get(url)

    override suspend fun downloadFile(url: String, outputFile: File, callback: DownloadCallback?): Boolean {
      downloads += Downloaded(url, outputFile)
      // 每卷 9KB，分三块上报（块粒度与真实 8KB buffer 同量级）
      val size = 9 * 1024L
      outputFile.writeBytes(ByteArray(size.toInt()))
      for (i in 1..3) {
        val read = (i * 1024L) * 3
        callback?.onProgress(read, size, (read * 100 / size).toInt())
      }
      callback?.onComplete(outputFile)
      return true
    }
  }

  private fun entryWithParts(): PackageEntry =
      PackageEntry(
          id = "android-native-kit",
          architecture = "arm64-v8a",
          version = "31.0.16996043",
          filename = "ndk-r31.tar.xz",
          url = "https://example.invalid/ndk-r31.tar.xz",
          sha256 = null, // 校验交给真实场景；这里只测进度链路
          parts = listOf(
              "https://example.invalid/ndk-r31.tar.xz.part.00",
              "https://example.invalid/ndk-r31.tar.xz.part.01",
          ),
      )

  private fun recorder(progress: MutableList<Triple<Long, Long, Int>>): DownloadCallback =
      object : DownloadCallback {
        override fun onProgress(bytesDownloaded: Long, totalBytes: Long, percentage: Int) {
          progress += Triple(bytesDownloaded, totalBytes, percentage)
        }

        override fun onComplete(file: File) {}

        override fun onError(error: Throwable) {}
      }

  /**
   * HEAD 失败（各卷大小未知）：退回「baseOffset + 本卷分母」的近似进度。
   *
   * <p>这是**刻意的取舍**：Gitee 分卷 URL 是 302→302→200 重定向链，OkHttp 的 HEAD
   * 在第一个 302 就拿不到 Content-Length（`contentLengthOf` 返回 null → wholeBytes=0）。
   * 此时如果完全不发进度（早期版本的行为），UI 停在「从镜像下载…」干等到完成
   * （PJA110 实测 NDK 440MB 分卷，下载实际在跑但界面零进度）。分母随卷增长
   * （9K→18K）是缺陷，但**有进度好过零进度**。
   */
  @Test
  fun multipartProgressReportsAcrossPartsWhenHeadFails() = runBlocking {
    val provider = FakeProvider(temp.root, headSizes = null)
    val entry = entryWithParts()
    val progress = mutableListOf<Triple<Long, Long, Int>>()

    val output = provider.downloadEntry(entry, recorder(progress))

    // 两卷各 9KB。HEAD 失败 → wholeBytes=0 → 退回 baseOffset+本卷分母：
    // 卷 1 分母 9K、卷 2 分母 18K，分子带 baseOffset 跨卷累计。
    assertTrue("进度必须被上报（不能零进度干等）", progress.isNotEmpty())
    val first = progress.filter { it.second == 9 * 1024L }
    assertTrue("第一卷进度分母为单卷大小", first.isNotEmpty())
    assertTrue(first.all { it.first <= 9 * 1024L })
    val second = progress.filter { it.second == 18 * 1024L }
    assertTrue("第二卷进度分母折算到 baseOffset+本卷", second.isNotEmpty())
    assertTrue("第二卷进度必须带 baseOffset（>9KB）", second.all { it.first > 9 * 1024L })
    assertEquals("下载顺序与清单一致", entry.parts, provider.downloads.map { it.url })
    assertEquals("两卷共 18KB 拼接完成", 18 * 1024L, output.length())
  }

  /** HEAD 拿到各卷大小：全程分母恒为各卷之和 18K，分子跨卷累计（总大小不变）。 */
  @Test
  fun multipartProgressHasStableDenominatorWhenHeadSucceeds() = runBlocking {
    val sizes = entryWithParts().parts.associateWith { 9 * 1024L }
    val provider = FakeProvider(temp.root, headSizes = sizes)
    val entry = entryWithParts()
    val progress = mutableListOf<Triple<Long, Long, Int>>()

    val output = provider.downloadEntry(entry, recorder(progress))

    // 核心断言：**每一条**进度的分母都是 18K（全部卷之和）。
    // 旧 bug：分母 = baseOffset + 本卷 Content-Length，每换一卷涨一截
    // （9K→18K），UI 上「总大小」一直变（PJA110 实测 NDK 分卷）。
    assertTrue("进度必须被上报", progress.isNotEmpty())
    assertTrue(
        "所有进度的分母必须恒为整体大小 18K：${progress.map { it.second }.distinct()}",
        progress.all { it.second == 18 * 1024L })
    // 分子跨卷累计：第一卷 ≤ 9K，第二卷（baseOffset=9K）> 9K
    val first = progress.takeWhile { it.first <= 9 * 1024L }
    assertTrue(first.isNotEmpty())
    assertTrue("第二卷进度必须带 baseOffset（>9KB）", progress.any { it.first > 9 * 1024L })
    // 百分比单调不减（块回调按序，兜底行在卷完成后）
    val percents = progress.map { it.third }
    assertEquals("百分比必须单调不减", percents.sorted(), percents)
    assertEquals("两卷共 18KB 拼接完成", 18 * 1024L, output.length())
  }
}
