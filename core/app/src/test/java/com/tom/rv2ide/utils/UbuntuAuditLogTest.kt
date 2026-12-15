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

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审计日志的 JSON 转义、单行格式与截断。 */
class UbuntuAuditLogTest {

  @Test
  fun escapeJsonEscapesQuotesBackslashesAndControlChars() {
    assertEquals("a\\\"b", UbuntuAuditLog.escapeJson("a\"b"))
    assertEquals("a\\\\b", UbuntuAuditLog.escapeJson("a\\b"))
    assertEquals("line1\\nline2\\r\\t", UbuntuAuditLog.escapeJson("line1\nline2\r\t"))
    assertEquals("\\u0001\\u001f", UbuntuAuditLog.escapeJson("\u0001\u001f"))
  }

  @Test
  fun formatEntryIsValidJsonWithExpectedFields() {
    val line =
        UbuntuAuditLog.formatEntry(
            timestamp = "2026-12-14T08:00:00Z",
            action = "install",
            detail = "line1\n\"quoted\" \\ path",
            success = false,
        )
    val json = JSONObject(line)
    assertEquals("2026-12-14T08:00:00Z", json.getString("ts"))
    assertEquals("install", json.getString("action"))
    assertEquals("line1\n\"quoted\" \\ path", json.getString("detail"))
    assertEquals(false, json.getBoolean("success"))
    assertTrue(!line.contains("\n"))
  }

  @Test
  fun overlongDetailIsTruncatedToLineLimitAndRemainsValidJson() {
    val line = UbuntuAuditLog.formatEntry("t", "action", "x".repeat(20_000), true)
    assertTrue("line=${line.length}", line.length <= UbuntuAuditLog.MAX_LINE_LENGTH)
    val json = JSONObject(line)
    assertEquals("action", json.getString("action"))
    assertTrue(json.getString("detail").endsWith("…"))
    assertEquals(true, json.getBoolean("success"))
  }

  @Test
  fun quotesInDetailCannotBreakOutOfJsonString() {
    val detail = "\";};{\"evil\":true,\"x\":\""
    val line = UbuntuAuditLog.formatEntry("t", "a", detail, true)
    val json = JSONObject(line)
    assertEquals(detail, json.getString("detail"))
  }
}
