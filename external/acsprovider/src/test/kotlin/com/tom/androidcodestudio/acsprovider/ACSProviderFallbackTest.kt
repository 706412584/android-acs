/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tom.androidcodestudio.acsprovider

import com.tom.androidcodestudio.acsprovider.models.ACSConfig
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * manifest 回退逻辑的回归测试：拉取失败**或版本不存在**都要换另一侧清单重查。
 *
 * <p>回归实机 bug（2026-12-11，r01 常规版装 NDK 31 报「获取文件名失败」）：
 * 上游 `acs-build-system` 的 manifest 停在 2025-09（NDK 最高 29），镜像清单后来加了
 * NDK 31 分卷。常规版主源是上游且**可达**——旧实现的回退只包住 downloadJson，
 * `Version not found` 发生在其后的 findPackageEntry，于是永不试镜像。
 *
 * <p>测试用假 downloadJson 按 URL 返回固定 JSON，不发真网络请求。
 */
class ACSProviderFallbackTest {

  private object FakeManifests {
    const val UPSTREAM_NO_NDK31 =
        """{"packages":[
            {"id":"android-native-kit","architecture":"arm64-v8a",
             "version":"29.0.14033849",
             "filename":"android-ndk-r29-aarch64-linux-android.tar.xz",
             "url":"https://example.invalid/r29.tar.xz","sha256":"aa"}
          ]}"""

    const val MIRROR_WITH_NDK31 =
        """{"packages":[
            {"id":"android-native-kit","architecture":"arm64-v8a",
             "version":"31.0.16996043","filename":"ndk-r31-aarch64.tar.xz",
             "url":"https://example.invalid/ndk-r31-aarch64.part.00",
             "parts":["https://example.invalid/ndk-r31-aarch64.part.00"],
             "sha256":"bb"}
          ]}"""
  }

  private fun provider(primary: String?, fallback: String?): ACSProvider {
    val dir = File(System.getProperty("java.io.tmpdir"), "acs-fallback-test")
    return object : ACSProvider(dir, dir, false) {
      override suspend fun downloadJson(url: String, silent: Boolean): String =
          when {
            url.endsWith("primary.json") ->
                primary ?: throw java.io.IOException("primary down (for test)")
            url.endsWith("fallback.json") ->
                fallback ?: throw java.io.IOException("fallback down (for test)")
            else -> throw IllegalStateException("unexpected url: $url")
          }
    }
  }

  private fun ndk31Config() =
      ACSConfig(
          jsonUrl = "https://example.invalid/primary.json",
          architecture = "arm64-v8a",
          packageId = "android-native-kit",
          version = "31.0.16996043",
          getField = "filename",
          directUrl = null,
          shouldDownload = false,
          fallbackJsonUrl = "https://example.invalid/fallback.json",
      )

  /** 核心回归：主清单可达但无 NDK 31 → 必须回退镜像清单并取到 filename。 */
  @Test
  fun getFieldFallsBackWhenVersionMissingFromPrimary() = runBlocking {
    val p = provider(FakeManifests.UPSTREAM_NO_NDK31, FakeManifests.MIRROR_WITH_NDK31)

    assertEquals("ndk-r31-aarch64.tar.xz", p.getField(ndk31Config()))
  }

  /** 主清单**拉取失败**（网络）也走回退——旧行为保持不变。 */
  @Test
  fun getFieldFallsBackWhenPrimaryUnreachable() = runBlocking {
    val p = provider(null, FakeManifests.MIRROR_WITH_NDK31)

    assertEquals("ndk-r31-aarch64.tar.xz", p.getField(ndk31Config()))
  }

  /** 两份清单都没有该版本：抛回退清单的错误（信息以备用清单为准），不再吞成成功。 */
  @Test
  fun getFieldThrowsWhenMissingFromBoth() = runBlocking {
    val p = provider(FakeManifests.UPSTREAM_NO_NDK31, FakeManifests.UPSTREAM_NO_NDK31)

    try {
      p.getField(ndk31Config())
      fail("expected IllegalArgumentException")
    } catch (e: IllegalArgumentException) {
      assertTrue(e.message!!.contains("31.0.16996043"))
    }
  }

  /** 没配 fallbackJsonUrl：版本不存在直接抛，不能回退到 null。 */
  @Test
  fun getFieldThrowsWithoutFallbackConfig() = runBlocking {
    val dir = File(System.getProperty("java.io.tmpdir"), "acs-fallback-test")
    val p = object : ACSProvider(dir, dir, false) {
      override suspend fun downloadJson(url: String, silent: Boolean): String =
          FakeManifests.UPSTREAM_NO_NDK31
    }
    val config = ndk31Config().copy(fallbackJsonUrl = null)

    try {
      p.getField(config)
      fail("expected IllegalArgumentException")
    } catch (e: IllegalArgumentException) {
      assertTrue(e.message!!.contains("31.0.16996043"))
    }
  }
}
