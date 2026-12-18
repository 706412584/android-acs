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

package com.tom.rv2ide.documentation

import com.tom.rv2ide.documentation.utils.RangeResponse
import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ported from CodeOnTheGo `documentation/RangeResponseTest.kt` (GPL-3.0).
 *
 * Covers the answer to a `Range` request. [delivered] plays the WebView's part, as Chromium's
 * `InputStreamReader` does it: skip to the range's first byte, then read to the end.
 */
class RangeResponseTest {
  private val content = ByteArray(1000) { (it * 7).toByte() }

  private fun delivered(
      reply: RangeResponse,
      first: Int,
  ): ByteArray =
      ByteArrayInputStream(content, 0, reply.streamLength).apply { skip(first.toLong()) }.readBytes()

  private fun assertWhole(reply: RangeResponse) {
    assertEquals(200, reply.status)
    assertEquals(mapOf("Accept-Ranges" to "bytes"), reply.headers)
    assertEquals(content.size, reply.streamLength)
    assertEquals(content.size, reply.sentLength)
    assertFalse(reply.rejected)
  }

  private fun assertPartial(
      range: String,
      first: Int,
      last: Int,
  ) {
    val reply = RangeResponse.of(range, content.size)

    assertEquals(206, reply.status)
    assertEquals("Partial Content", reply.reason)
    assertEquals(
        mapOf(
            "Accept-Ranges" to "bytes",
            "Content-Range" to "bytes $first-$last/1000",
        ),
        reply.headers,
    )
    assertArrayEquals(content.copyOfRange(first, last + 1), delivered(reply, first))
    assertEquals(last - first + 1, reply.sentLength)
    assertFalse(reply.rejected)
  }

  @Test
  fun aRequestWithNoRangeGetsTheWholeContentAndIsToldRangesWork() {
    assertWhole(RangeResponse.of(null, content.size))
  }

  @Test
  fun anOpenRangeFromPartwayThroughGetsA206FromThatByte() {
    assertPartial("bytes=600-", 600, 999)
  }

  @Test
  fun aClosedRangeDeliversNoBytesPastItsEnd() {
    assertPartial("bytes=0-99", 0, 99)
    assertPartial("bytes=250-260", 250, 260)
    assertPartial("bytes=5-5", 5, 5)
  }

  @Test
  fun aSuffixRangeDeliversTheLastBytes() {
    assertPartial("bytes=-300", 700, 999)
  }

  @Test
  fun aRangeRunningPastTheEndIsCutAtTheEnd() {
    assertPartial("bytes=900-5000", 900, 999)
    assertPartial("bytes=-5000", 0, 999)
  }

  @Test
  fun theUnitIsMatchedRegardlessOfCaseAndBlanksAndEmptyItemsAreSkipped() {
    assertPartial(" Bytes = 10 - 19 ", 10, 19)
    assertPartial("bytes=10-19,", 10, 19)
    assertPartial("bytes=10-19, ", 10, 19)
  }

  @Test
  fun aPlusSignIsReadAsTheWebViewReadsIt() {
    assertPartial("bytes=+5-", 5, 999)
  }

  @Test
  fun aLastPositionOfMinusOneReadsAsAnOpenRange() {
    assertPartial("bytes=5--1", 5, 999)
  }

  @Test
  fun severalRangesGetTheWholeContent() {
    assertWhole(RangeResponse.of("bytes=0-9,20-29", content.size))
  }

  @Test
  fun aRangeTheWebViewRejectsGetsA200AndCountsAsNothingSent() {
    val rejected =
        listOf(
            "bytes=1000-",
            "bytes=9-0",
            "bytes=-0",
            "bytes=abc",
            "items=0-9",
            "bytes 0-9",
            "bytes=",
            "bytes=0-9,abc",
            "bytes=0-9,9-0",
            "bytes=5-\u000b",
        )
    for (range in rejected) {
      val reply = RangeResponse.of(range, content.size)

      assertEquals(range, 200, reply.status)
      assertEquals(range, content.size, reply.streamLength)
      assertEquals(range, 0, reply.sentLength)
      assertTrue(range, reply.rejected)
    }
  }

  @Test
  fun emptyContentIsNeverCut() {
    for (range in listOf("bytes=0-", "bytes=-5")) {
      val reply = RangeResponse.of(range, 0)

      assertEquals(200, reply.status)
      assertEquals(0, reply.streamLength)
    }
  }

  @Test
  fun findsTheRangeHeaderWhateverTheCaseOfItsName() {
    assertEquals("bytes=0-", DocumentationRequestInterceptor.rangeHeader(mapOf("range" to "bytes=0-")))
    assertEquals("bytes=5-", DocumentationRequestInterceptor.rangeHeader(mapOf("Range" to "bytes=5-")))
    assertNull(DocumentationRequestInterceptor.rangeHeader(mapOf("Accept" to "*/*")))
    assertNull(DocumentationRequestInterceptor.rangeHeader(null))
  }
}
