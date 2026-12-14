package com.tom.rv2ide.activities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangelogIndexTest {
  @Test fun installedVersionWinsAfterRevisionReset() {
    val index = ChangelogIndex("v1.0.0+gh.r01-local", arrayOf(
        "1.0.0+gh.r41.md", "1.0.0+gh.r01.md", "1.0.0+gh.r10.md", "v1.0.0+gh.r2.md"))

    assertEquals("1.0.0+gh.r01", index.currentVersion)
    assertEquals("1.0.0+gh.r01.md", index.currentFile)
    // 历史只列新仓库编号且 ≤ 装机编号：r01 是新仓首发，历史为空。
    assertTrue(index.history.isEmpty())
  }

  @Test fun preservesAssetNamesAndPrefersUnprefixedDuplicates() {
    val index = ChangelogIndex("1.0.0+gh.r06", arrayOf(
        "v1.0.0+gh.r06.md", "v1.0.0+gh.r07.md", "1.0.0+gh.r07.md", "v1.0.0+gh.r2.md",
        "v2.7.3-r1.02.md", "v1.0.0+gh.r2-hotfix.md"))

    assertEquals("v1.0.0+gh.r06.md", index.currentFile)
    // r07 是旧仓编号（> r06 装机），v2.7.3 是旧式命名——都不列；
    // r2-hotfix / r2 是新仓早期版本（< r06），按降序列出。
    assertEquals(listOf("v1.0.0+gh.r2-hotfix.md", "v1.0.0+gh.r2.md"), index.history)
  }

  @Test fun missingCurrentDoesNotPromoteHistoryOrIncludeOtherDocuments() {
    val index = ChangelogIndex("1.0.0+gh.r01", arrayOf(
        "README.md", "ai-notice.md", "android-system-requirements.md", "1.0.0+gh.r01-local.md",
        "1.0.0+gh.r41.md", "../1.0.0+gh.r01.md", "1.0.0+gh.r1.md", "1.0.0+gh.r2.md.bak"))

    assertNull(index.currentFile)
    // r41（旧仓编号）排除；r1（新仓早期，r1 < r01 数值 1 ≤ 1）保留。
    assertEquals(listOf("1.0.0+gh.r1.md"), index.history)
  }

  @Test fun emptyOrCurrentOnlyHasNoHistory() {
    val version = "1.0.0+gh.r01"
    val empty = ChangelogIndex(version, emptyArray())
    assertNull(empty.currentFile)
    assertTrue(empty.history.isEmpty())
    val current = ChangelogIndex(version, arrayOf("v$version.md", "$version.md"))
    assertEquals("$version.md", current.currentFile)
    assertTrue(current.history.isEmpty())
  }

  @Test fun newRepoHistoryOnlyListsLowerRevisions() {
    // r05 装机：新仓历史应只有 r1~r4；r06+ 是旧仓编号，v2.7.3 是旧式命名。
    val index = ChangelogIndex("1.0.0+gh.r05", arrayOf(
        "1.0.0+gh.r02.md", "1.0.0+gh.r03.md", "1.0.0+gh.r04.md", "1.0.0+gh.r06.md",
        "1.0.0+gh.r41.md", "v2.7.3-r1.02.md", "v1.0.0+gh.r0.md"))

    assertEquals(listOf("1.0.0+gh.r04.md", "1.0.0+gh.r03.md", "1.0.0+gh.r02.md"), index.history)
  }
}
