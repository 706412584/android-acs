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
package com.tom.rv2ide.plugins.market

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 市场清单解析与版本比较的纯逻辑测试。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PluginMarketIndexTest {
  @Test
  fun parsesValidEntriesAndDropsInvalidOnes() {
    val text =
      """
      {
        "schemaVersion": 1,
        "plugins": [
          {
            "id": "sample.ai-echo-backend",
            "name": "AI Echo Backend",
            "description": "echo backend",
            "nameZh": "AI 回声后端",
            "descriptionZh": "回声后端说明",
            "version": "1.0.0",
            "publisher": "AndroidIDE-ACS",
            "category": "AI",
            "architectures": [],
            "permissions": [],
            "downloadUrl": "https://github.com/706412584/android-acs-plugins/releases/download/plugins-v1/ai-echo-backend.cgp",
            "sha256": "74249a90f94f7edfdc169fa12d4d18c4f191666620afc9923a4384574a61148e",
            "sizeBytes": 641152,
            "minAppVersionCode": 1056,
            "trust": "verified",
            "updatedAt": "2026-12-20T00:45:00+08:00"
          },
          {
            "id": "bad id",
            "version": "1.0.0",
            "downloadUrl": "https://example.com/a.cgp",
            "sha256": "74249a90f94f7edfdc169fa12d4d18c4f191666620afc9923a4384574a61148e"
          },
          {
            "id": "community.plugin",
            "name": "Community",
            "version": "2.0.0",
            "downloadUrl": "http://example.com/a.cgp",
            "sha256": "74249a90f94f7edfdc169fa12d4d18c4f191666620afc9923a4384574a61148e"
          }
        ]
      }
      """.trimIndent()

    val index = PluginMarketIndex.parse(text)
    assertEquals(1, index.plugins.size)
    val entry = index.plugins.single()
    assertEquals("sample.ai-echo-backend", entry.id)
    assertEquals(TrustLevel.VERIFIED, entry.trust)
    assertTrue(entry.official)
    assertEquals("ai-echo-backend.cgp", entry.fileName)
    assertTrue(entry.supports(listOf("arm64-v8a")))
    assertEquals("AI 回声后端", entry.localizedName("zh"))
    assertEquals("回声后端说明", entry.localizedDescription("zh-CN"))
    assertEquals("AI Echo Backend", entry.localizedName("en"))
    assertEquals("echo backend", entry.localizedDescription("en"))
  }

  @Test
  fun localizedFieldsFallBackToBaseValues() {
    val entry = MarketPlugin(id = "community.plugin", name = "Community", description = "Base")
    assertEquals("Community", entry.localizedName("zh"))
    assertEquals("Base", entry.localizedDescription("zh"))
  }

  @Test
  fun versionComparisonUsesNumericSegments() {
    assertTrue(isNewerVersion("1.0.1", "1.0.0"))
    assertTrue(isNewerVersion("1.2.0", "1.1.9"))
    assertFalse(isNewerVersion("1.0.0", "1.0.0"))
    assertFalse(isNewerVersion("1.0.0", "1.0.1"))
    assertTrue(isNewerVersion("2.0.0-rc1", "1.9.9"))
  }
}