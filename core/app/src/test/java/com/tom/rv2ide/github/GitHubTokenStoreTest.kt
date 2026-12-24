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
package com.tom.rv2ide.github

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 统一 GitHub 令牌存储：读写、旧存储回退/回填与退出清理。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GitHubTokenStoreTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  private fun prefs(file: String): SharedPreferences = context.getSharedPreferences(file, Context.MODE_PRIVATE)

  @Before
  fun setUp() {
    GitHubTokenStore.opener = { ctx, name -> ctx.getSharedPreferences(name, Context.MODE_PRIVATE) }
    GitHubTokenStore.resetForTest()
    listOf(
      GitHubTokenStore.FILE,
      GitHubTokenStore.LEGACY_CLOUD_FILE,
      GitHubTokenStore.LEGACY_SUBMISSION_FILE,
    ).forEach { prefs(it).edit().clear().commit() }
  }

  @After
  fun tearDown() {
    GitHubTokenStore.resetForTest()
    GitHubTokenStore.opener = null
  }

  @Test
  fun saveAndReadBackFromUnifiedStore() {
    assertFalse(GitHubTokenStore.hasToken(context))
    assertTrue(GitHubTokenStore.save(context, " gho_unified ", " alice ", "repo workflow"))

    assertEquals("gho_unified", GitHubTokenStore.token(context))
    assertEquals("alice", GitHubTokenStore.login(context))
    assertEquals("repo workflow", GitHubTokenStore.scopes(context))
    assertTrue(GitHubTokenStore.isLoggedIn(context))
    assertTrue(GitHubTokenStore.isPersistent(context))
    // 新文件 github_auth 已写入，旧文件保持不动。
    assertEquals("gho_unified", prefs(GitHubTokenStore.FILE).getString("token", null))
    assertNull(prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).getString("github_pat", null))
    assertNull(prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE).getString("oauth_token", null))
  }

  @Test
  fun legacyPluginSubmissionTokenIsReadAndBackfilled() {
    prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE)
      .edit()
      .putString("oauth_token", "gho_submission")
      .putString("login", "bob")
      .putString("scopes", "public_repo")
      .commit()

    assertEquals("gho_submission", GitHubTokenStore.token(context))
    assertEquals("bob", GitHubTokenStore.login(context))
    assertEquals("public_repo", GitHubTokenStore.scopes(context))
    // 回填到统一存储（旧文件保留）。
    assertEquals("gho_submission", prefs(GitHubTokenStore.FILE).getString("token", null))
    assertEquals("bob", prefs(GitHubTokenStore.FILE).getString("login", null))
    assertEquals("public_repo", prefs(GitHubTokenStore.FILE).getString("scopes", null))
    assertEquals(
      "gho_submission",
      prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE).getString("oauth_token", null),
    )

    // 模拟重启（清对象缓存）：直接从统一存储读出，不再依赖旧文件。
    GitHubTokenStore.resetForTest()
    prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE).edit().clear().commit()
    assertEquals("gho_submission", GitHubTokenStore.token(context))
    assertEquals("bob", GitHubTokenStore.login(context))
  }

  @Test
  fun legacyCloudBuildTokenIsReadWithUnifiedScopeAndNoLogin() {
    prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).edit().putString("github_pat", "ghp_cloud").commit()

    assertEquals("ghp_cloud", GitHubTokenStore.token(context))
    assertNull(GitHubTokenStore.login(context))
    assertEquals("repo workflow", GitHubTokenStore.scopes(context))
    assertEquals("ghp_cloud", prefs(GitHubTokenStore.FILE).getString("token", null))
  }

  @Test
  fun legacyCloudTokenWinsOverLegacySubmissionToken() {
    prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).edit().putString("github_pat", "ghp_cloud").commit()
    prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE)
      .edit()
      .putString("oauth_token", "gho_submission")
      .putString("login", "bob")
      .commit()

    // 云编译旧存储的 scope（repo workflow）是投稿所需权限的超集，优先采用。
    assertEquals("ghp_cloud", GitHubTokenStore.token(context))
  }

  @Test
  fun unifiedStoreWinsOverLegacyStores() {
    prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).edit().putString("github_pat", "ghp_cloud").commit()
    assertTrue(GitHubTokenStore.save(context, "gho_new", "alice", "repo workflow"))

    assertEquals("gho_new", GitHubTokenStore.token(context))
    assertEquals("alice", GitHubTokenStore.login(context))
  }

  @Test
  fun saveTokenResetsStaleLoginAndSetsUnifiedScope() {
    assertTrue(GitHubTokenStore.save(context, "gho_one", "alice", "repo workflow"))
    GitHubTokenStore.saveToken(context, "gho_two")

    assertEquals("gho_two", GitHubTokenStore.token(context))
    assertNull(GitHubTokenStore.login(context))
    assertEquals("repo workflow", GitHubTokenStore.scopes(context))
  }

  @Test
  fun clearRemovesUnifiedAndLegacyTokensSoTheyCannotResurrect() {
    prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).edit().putString("github_pat", "ghp_cloud").commit()
    prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE)
      .edit()
      .putString("oauth_token", "gho_submission")
      .putString("login", "bob")
      .putString("scopes", "public_repo")
      .commit()
    assertTrue(GitHubTokenStore.save(context, "gho_unified", "alice", "repo workflow"))

    GitHubTokenStore.clear(context)

    assertNull(GitHubTokenStore.token(context))
    assertNull(GitHubTokenStore.login(context))
    assertNull(GitHubTokenStore.scopes(context))
    assertFalse(GitHubTokenStore.hasToken(context))
    assertNull(prefs(GitHubTokenStore.FILE).getString("token", null))
    assertNull(prefs(GitHubTokenStore.LEGACY_CLOUD_FILE).getString("github_pat", null))
    assertNull(prefs(GitHubTokenStore.LEGACY_SUBMISSION_FILE).getString("oauth_token", null))

    GitHubTokenStore.resetForTest()
    assertNull(GitHubTokenStore.token(context))
  }

  @Test
  fun degradedStorageKeepsTokenInMemoryForSession() {
    GitHubTokenStore.resetForTest()
    GitHubTokenStore.opener = { _, _ -> null }

    assertFalse(GitHubTokenStore.isPersistent(context))
    assertFalse(GitHubTokenStore.save(context, "gho_mem", "alice", "repo workflow"))
    assertEquals("gho_mem", GitHubTokenStore.token(context))
    assertEquals("alice", GitHubTokenStore.login(context))
    assertEquals("repo workflow", GitHubTokenStore.scopes(context))

    GitHubTokenStore.clear(context)
    assertNull(GitHubTokenStore.token(context))
  }
}
