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
package com.tom.rv2ide.artificial.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** github_cli / github_cli_write 的命令白名单与 token 脱敏。 */
class GitHubCliPolicyTest {
  @Test
  fun readAllowsOnlyWhitelistedQueries() {
    assertNull(GitHubCliPolicy.validate(listOf("pr", "list", "--limit", "10"), false))
    assertNull(GitHubCliPolicy.validate(listOf("pr", "view", "12", "--json", "title,state,url"), false))
    assertNull(GitHubCliPolicy.validate(listOf("pr", "diff", "12"), false))
    assertNull(GitHubCliPolicy.validate(listOf("issue", "view", "3"), false))
    assertNull(GitHubCliPolicy.validate(listOf("run", "view", "123", "--log"), false))
    assertNull(GitHubCliPolicy.validate(listOf("workflow", "list"), false))
    assertNull(GitHubCliPolicy.validate(listOf("release", "list"), false))
    assertNull(GitHubCliPolicy.validate(listOf("repo", "view"), false))
    assertNull(GitHubCliPolicy.validate(listOf("search", "issues", "bug", "--repo", "o/r"), false))
    assertNull(GitHubCliPolicy.validate(listOf("status"), false))
  }

  @Test
  fun readRejectsWritesAuthApiAndUnsafeFlags() {
    assertNotNull(GitHubCliPolicy.validate(emptyList(), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "--json"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "create", "--title", "x"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("issue", "close", "1"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("auth", "token"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("api", "/user"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("config", "get", "editor"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("extension", "list"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("--repo", "o/r", "pr", "list"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "list", "--web"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "view", "-w"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "list", "--debug"), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "list", ""), false))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "list\n--web"), false))
  }

  @Test
  fun writeAllowsOnlyWhitelistedMutations() {
    assertNull(GitHubCliPolicy.validate(listOf("pr", "create", "--title", "t", "--base", "main"), true))
    assertNull(GitHubCliPolicy.validate(listOf("pr", "comment", "12", "--body", "hi"), true))
    assertNull(GitHubCliPolicy.validate(listOf("pr", "merge", "12", "--squash"), true))
    assertNull(GitHubCliPolicy.validate(listOf("issue", "create", "--title", "t"), true))
    assertNull(GitHubCliPolicy.validate(listOf("release", "create", "v1.0", "--notes", "n"), true))
    assertNull(GitHubCliPolicy.validate(listOf("release", "upload", "v1.0", "app.apk"), true))
    assertNull(GitHubCliPolicy.validate(listOf("workflow", "run", "build.yml"), true))
    assertNull(GitHubCliPolicy.validate(listOf("run", "rerun", "123"), true))
  }

  @Test
  fun writeRejectsReadsAuthApiAndDangerousCommands() {
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "list"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("issue", "view", "1"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("auth", "login"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("auth", "token"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("api", "-X", "DELETE", "/repos/o/r"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("release", "delete", "v1.0"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("repo", "delete", "o/r"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("secret", "set", "NAME"), true))
    assertNotNull(GitHubCliPolicy.validate(listOf("pr", "create", "--web"), true))
  }

  @Test
  fun redactHidesTokenAndGitHubTokenShapes() {
    val token = "gho_ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    assertEquals("token *** ok", GitHubCliPolicy.redact("token $token ok", token))
    assertEquals("x *** y", GitHubCliPolicy.redact("x ghp_1234567890abcdefghijklmnop y", ""))
    assertEquals("x *** y", GitHubCliPolicy.redact("x github_pat_abcdefghijklmnopqrstuvwxyz y", ""))
    assertEquals("plain output", GitHubCliPolicy.redact("plain output", token))
    assertTrue(GitHubCliPolicy.redact("", token).isEmpty())
  }
}
