/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批量粘贴与状态码解析的边界。 */
class ProviderKeyBulkParserTest {

  @Test
  fun parsesTabPipeAndPlainLines() {
    val result =
        ProviderKeyBulkParser.parse(
            """
            工作号	sk-work
            备用|sk-backup
            sk-plain
            """.trimIndent())
    assertEquals(3, result.entries.size)
    assertEquals("工作号", result.entries[0].label)
    assertEquals("sk-work", result.entries[0].value)
    assertEquals("备用", result.entries[1].label)
    assertEquals("sk-backup", result.entries[1].value)
    assertEquals("", result.entries[2].label)
    assertEquals("sk-plain", result.entries[2].value)
    assertTrue(result.skippedLines.isEmpty())
  }

  @Test
  fun skipsCommentsBlankLinesAndDuplicates() {
    val result =
        ProviderKeyBulkParser.parse(
            """
            # 注释
            sk-a

            sk-a
            sk-b
            """.trimIndent())
    assertEquals(2, result.entries.size)
    assertEquals(listOf(1, 3, 4), result.skippedLines)
  }

  @Test
  fun rejectsValuesWithWhitespace() {
    val result = ProviderKeyBulkParser.parse("bad key\nsk-ok")
    assertEquals(1, result.entries.size)
    assertEquals("sk-ok", result.entries[0].value)
    assertEquals(listOf(1), result.skippedLines)
  }

  @Test
  fun parsesStatusCodes() {
    assertEquals(listOf(401, 403, 402, 429), ProviderKeyBulkParser.parseStatusCodes("401,403,402,429"))
    assertEquals(listOf(401, 418), ProviderKeyBulkParser.parseStatusCodes("401，418"))
    assertEquals(emptyList<Int>(), ProviderKeyBulkParser.parseStatusCodes("  "))
    assertNull(ProviderKeyBulkParser.parseStatusCodes("401,abc"))
    assertNull(ProviderKeyBulkParser.parseStatusCodes("99"))
    assertNull(ProviderKeyBulkParser.parseStatusCodes("600"))
  }
}
