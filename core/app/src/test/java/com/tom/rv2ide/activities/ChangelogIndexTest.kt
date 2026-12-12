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
    assertEquals(listOf("1.0.0+gh.r41.md", "1.0.0+gh.r10.md", "v1.0.0+gh.r2.md"), index.history)
  }

  @Test fun preservesAssetNamesAndPrefersUnprefixedDuplicates() {
    val index = ChangelogIndex("1.0.0+gh.r06", arrayOf(
        "v1.0.0+gh.r06.md", "v1.0.0+gh.r07.md", "1.0.0+gh.r07.md", "v1.0.0+gh.r2.md",
        "v2.7.3-r1.02.md", "v1.0.0+gh.r2-hotfix.md"))

    assertEquals("v1.0.0+gh.r06.md", index.currentFile)
    assertEquals(listOf("1.0.0+gh.r07.md", "v1.0.0+gh.r2-hotfix.md", "v1.0.0+gh.r2.md",
        "v2.7.3-r1.02.md"), index.history)
  }

  @Test fun missingCurrentDoesNotPromoteHistoryOrIncludeOtherDocuments() {
    val index = ChangelogIndex("1.0.0+gh.r01", arrayOf(
        "README.md", "ai-notice.md", "android-system-requirements.md", "1.0.0+gh.r01-local.md",
        "1.0.0+gh.r41.md", "../1.0.0+gh.r01.md", "1.0.0+gh.r1.md", "1.0.0+gh.r2.md.bak"))

    assertNull(index.currentFile)
    assertEquals(listOf("1.0.0+gh.r41.md", "1.0.0+gh.r1.md"), index.history)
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
}
