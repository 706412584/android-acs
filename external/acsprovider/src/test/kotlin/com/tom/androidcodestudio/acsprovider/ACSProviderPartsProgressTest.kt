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

  /** HEAD 失败（各卷大小未知）：进度全靠卷内折算，分母来自 GET 的 Content-Length。 */
  @Test
  fun multipartProgressReportsAcrossPartsWhenHeadFails() = runBlocking {
    val provider = FakeProvider(temp.root, headSizes = null)
    val entry = entryWithParts()
    val progress = mutableListOf<Triple<Long, Long, Int>>()

    val output = provider.downloadEntry(entry, recorder(progress))

    // 两卷各 9KB。HEAD 失败 → 整体 totalBytes 为 0，卷完成兜底行不发；
    // 卷 1（baseOffset=0）分母 9K，卷 2（baseOffset=9K）分母 18K、分子 > 9K。
    assertTrue("进度必须被上报", progress.isNotEmpty())
    val first = progress.filter { it.second == 9 * 1024L }
    assertTrue("第一卷进度分母应为单卷大小", first.isNotEmpty())
    assertTrue(first.all { it.first <= 9 * 1024L })
    val second = progress.filter { it.second == 18 * 1024L }
    assertTrue("第二卷进度必须折算到整体分母", second.isNotEmpty())
    assertTrue("第二卷进度必须带 baseOffset（>9KB）", second.all { it.first > 9 * 1024L })
    assertEquals("下载顺序与清单一致", entry.parts, provider.downloads.map { it.url })
    assertEquals("两卷共 18KB 拼接完成", 18 * 1024L, output.length())
  }

  /** HEAD 拿到各卷大小：卷完成后以真实累计字节上报兜底（分母 = 各卷之和 18K）。 */
  @Test
  fun multipartProgressHasCumulativeUpdatesWhenHeadSucceeds() = runBlocking {
    val sizes = entryWithParts().parts.associateWith { 9 * 1024L }
    val provider = FakeProvider(temp.root, headSizes = sizes)
    val entry = entryWithParts()
    val progress = mutableListOf<Triple<Long, Long, Int>>()

    provider.downloadEntry(entry, recorder(progress))

    // 卷完成的兜底行：分母 18K，分子分别为 9K（卷 1 完成）与 18K（卷 2 完成）。
    val cumulative = progress.filter { it.second == 18 * 1024L }.map { it.first }
    assertTrue("卷 1 完成后应报 9KB：$cumulative", cumulative.contains(9 * 1024L))
    assertTrue("卷 2 完成后应报 18KB：$cumulative", cumulative.contains(18 * 1024L))
    // 无论 HEAD 成败，分母都必须 > 0（不发假进度）
    assertTrue(progress.all { it.second > 0 })
  }
}
