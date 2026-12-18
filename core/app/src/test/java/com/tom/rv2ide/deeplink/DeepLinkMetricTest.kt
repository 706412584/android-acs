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
package com.tom.rv2ide.deeplink

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 要求：埋点深度/selector 由请求推导；非数字行仍计 LINE；只输出项目名 hash，
 * 通配符与无请求不带 hash。
 */
class DeepLinkMetricTest {

  private val recorded = mutableListOf<DeepLinkMetric>()

  @Before
  fun setUp() {
    DeepLinkMetrics.sink = DeepLinkMetricsSink { recorded.add(it) }
  }

  @After
  fun tearDown() {
    DeepLinkMetrics.resetForTest()
  }

  private fun request(url: String): DeepLinkRequest =
      DeepLinkRequest.parseUrl(url) ?: error("expected valid url: $url")

  @Test
  fun depthReflectsDeepestSegment() {
    assertEquals(
        DeepLinkDepth.PROJECT,
        DeepLinkMetrics.depthOf(request("https://android-acs.dev/device/open/project/App")),
    )
    assertEquals(
        DeepLinkDepth.FILE,
        DeepLinkMetrics.depthOf(
            request("https://android-acs.dev/device/open/project/App/file/Main.kt")),
    )
    assertEquals(
        DeepLinkDepth.LINE,
        DeepLinkMetrics.depthOf(
            request("https://android-acs.dev/device/open/project/App/file/Main.kt/line/12")),
    )
    assertEquals(
        DeepLinkDepth.COLUMN,
        DeepLinkMetrics.depthOf(
            request(
                "https://android-acs.dev/device/open/project/App/file/Main.kt/line/12/column/4")),
    )
  }

  @Test
  fun nonNumericLineStillCountsAsLine() {
    assertEquals(
        DeepLinkDepth.LINE,
        DeepLinkMetrics.depthOf(
            request("https://android-acs.dev/device/open/project/App/file/Main.kt/line/abc")),
    )
  }

  @Test
  fun invalidRequestIsUnknown() {
    assertEquals(DeepLinkDepth.UNKNOWN, DeepLinkMetrics.depthOf(null))
    assertEquals(DeepLinkSelector.NAME, DeepLinkMetrics.selectorOf(null))
  }

  @Test
  fun namedRequestRecordsHashButNotName() {
    val req = request("https://android-acs.dev/device/open/project/MyApp/file/a.kt")
    DeepLinkMetrics.record(req, DeepLinkOutcome.RECEIVED, now = 123L)

    val metric = recorded.single()
    assertEquals(DeepLinkOutcome.RECEIVED, metric.outcome)
    assertEquals(DeepLinkSelector.NAME, metric.selector)
    assertEquals(DeepLinkDepth.FILE, metric.depth)
    assertEquals("MyApp".hashCode().toLong(), metric.projectNameHash)
    assertEquals(123L, metric.timestamp)
  }

  @Test
  fun wildcardRequestHasCurrentSelectorAndNoHash() {
    val req = request("https://android-acs.dev/device/open/project/%3C%2A%3E/file/a.kt")
    DeepLinkMetrics.record(req, DeepLinkOutcome.NO_PROJECT_OPEN)

    val metric = recorded.single()
    assertEquals(DeepLinkSelector.CURRENT, metric.selector)
    assertNull(metric.projectNameHash)
  }

  @Test
  fun requestlessOutcomeHasNoHash() {
    DeepLinkMetrics.recordWithoutRequest(DeepLinkOutcome.INVALID_LINK, now = 7L)

    val metric = recorded.single()
    assertEquals(DeepLinkDepth.UNKNOWN, metric.depth)
    assertEquals(DeepLinkOutcome.INVALID_LINK, metric.outcome)
    assertNull(metric.projectNameHash)
    assertEquals(7L, metric.timestamp)
  }
}
