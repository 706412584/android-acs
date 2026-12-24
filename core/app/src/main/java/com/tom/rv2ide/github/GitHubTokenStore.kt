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

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 全应用统一的 GitHub 令牌存储：云编译 / GitHub Actions、插件投稿、AI GitHub 工具共用。
 *
 * <p><b>为什么统一</b>：云编译与插件投稿复用同一个 OAuth App（Device Flow），此前各存一套
 * EncryptedSharedPreferences，登录一边另一边仍是「未登录」，AI 的 GitHub 工具也只认云编译的
 * token。统一后任意入口登录一次，全部功能（含 AI 工具）共享同一份登录态。
 *
 * <p><b>存储</b>：`EncryptedSharedPreferences("github_auth")`（Android Keystore 主密钥），
 * 字段 `token` / `login` / `scopes`。`login` 允许为空（云编译登录只拿 token，使用方按需用
 * `GET /user` 补全）。
 *
 * <p><b>兼容旧存储（升级后不掉登录）</b>：读取顺序 `github_auth` → 旧云编译
 * `cloud_build_credentials`（`github_pat`，scope 按 `repo workflow`）→ 旧插件投稿
 * `plugin_submission_auth`（`oauth_token`/`login`/`scopes`）。读到旧令牌时原子回填
 * `github_auth`，旧文件保持不动（回滚安全）。[clear] 同时清除新旧两处，避免退出后旧令牌
 * 又被回退读出。
 *
 * <p><b>降级</b>：EncryptedSharedPreferences 创建失败（Keystore 异常等）时不崩溃：
 * [isPersistent] 返回 false，令牌只保存在进程内存里，本次会话仍可用。
 */
object GitHubTokenStore {
  /** OAuth App 的 client id（公开标识，非机密）。 */
  const val GITHUB_OAUTH_CLIENT_ID = "Ov23ctm4BhhWs17BDw5F"

  /** 统一 scope：`repo`（推代码/建仓/AI 读写 issue、PR）+ `workflow`（触发 Actions）。 */
  const val GITHUB_OAUTH_SCOPE = "repo workflow"

  internal const val FILE = "github_auth"
  private const val KEY_TOKEN = "token"
  private const val KEY_LOGIN = "login"
  private const val KEY_SCOPES = "scopes"

  internal const val LEGACY_CLOUD_FILE = "cloud_build_credentials"
  private const val LEGACY_CLOUD_TOKEN = "github_pat"

  internal const val LEGACY_SUBMISSION_FILE = "plugin_submission_auth"
  private const val LEGACY_SUBMISSION_TOKEN = "oauth_token"
  private const val LEGACY_SUBMISSION_LOGIN = "login"
  private const val LEGACY_SUBMISSION_SCOPES = "scopes"

  /** 一次登录的完整状态；`login`/`scopes` 允许为空（旧云编译存储没有这两项）。 */
  data class Auth(
    val token: String,
    val login: String? = null,
    val scopes: String? = null,
  )

  /** 存储不可用时的本次会话内存副本（进程内有效）。 */
  @Volatile private var memory: Auth? = null

  private class Slot(
    val file: String,
  ) {
    @Volatile private var value: SharedPreferences? = null

    @Volatile private var loaded: Boolean = false

    fun get(
      context: Context,
      open: (Context, String) -> SharedPreferences?,
    ): SharedPreferences? {
      if (loaded) return value
      synchronized(this) {
        if (!loaded) {
          value = open(context, file)
          loaded = true
        }
      }
      return value
    }

    fun reset() {
      synchronized(this) {
        value = null
        loaded = false
      }
    }
  }

  private val primarySlot = Slot(FILE)
  private val cloudSlot = Slot(LEGACY_CLOUD_FILE)
  private val submissionSlot = Slot(LEGACY_SUBMISSION_FILE)

  /** 单测注入入口（Robolectric 下没有 Android Keystore，改用普通 SharedPreferences）。 */
  @VisibleForTesting internal var opener: ((Context, String) -> SharedPreferences?)? = null

  @VisibleForTesting
  internal fun resetForTest() {
    memory = null
    primarySlot.reset()
    cloudSlot.reset()
    submissionSlot.reset()
  }

  private fun open(
    context: Context,
    file: String,
  ): SharedPreferences? {
    val app = context.applicationContext ?: context
    opener?.let { return runCatching { it(app, file) }.getOrNull() }
    return runCatching {
      val masterKey = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
      EncryptedSharedPreferences.create(
        app,
        file,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
      )
    }.getOrNull()
  }

  private fun readAuth(
    prefs: SharedPreferences?,
    tokenKey: String,
    loginKey: String?,
    scopesKey: String?,
  ): Auth? {
    if (prefs == null) return null
    val token = runCatching { prefs.getString(tokenKey, null) }.getOrNull()?.trim().orEmpty()
    if (token.isEmpty()) return null
    val login =
      loginKey?.let { key ->
        runCatching { prefs.getString(key, null) }
          .getOrNull()
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
      }
    val scopes =
      scopesKey?.let { key ->
        runCatching { prefs.getString(key, null) }
          .getOrNull()
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
      }
    return Auth(token, login, scopes)
  }

  private fun writeAuth(
    prefs: SharedPreferences,
    auth: Auth,
  ): Boolean =
    runCatching {
      val editor =
        prefs.edit().putString(KEY_TOKEN, auth.token).apply {
          if (auth.login != null) putString(KEY_LOGIN, auth.login) else remove(KEY_LOGIN)
          if (auth.scopes != null) putString(KEY_SCOPES, auth.scopes) else remove(KEY_SCOPES)
        }
      editor.apply()
      true
    }.getOrDefault(false)

  private fun legacyAuth(context: Context): Auth? {
    // 旧云编译存储优先：它申请的是 repo workflow，覆盖投稿所需权限（public_repo）。
    readAuth(cloudSlot.get(context, ::open), LEGACY_CLOUD_TOKEN, null, null)?.let {
      return Auth(it.token, null, GITHUB_OAUTH_SCOPE)
    }
    return readAuth(
      submissionSlot.get(context, ::open),
      LEGACY_SUBMISSION_TOKEN,
      LEGACY_SUBMISSION_LOGIN,
      LEGACY_SUBMISSION_SCOPES,
    )
  }

  /** 当前登录态（统一存储优先，否则回退旧存储并回填）。未登录返回 null。 */
  fun auth(context: Context): Auth? {
    val primary = primarySlot.get(context, ::open)
    readAuth(primary, KEY_TOKEN, KEY_LOGIN, KEY_SCOPES)?.let { return it }
    if (primary == null) {
      memory?.let { return it }
    }
    val legacy = legacyAuth(context) ?: return null
    if (primary != null) {
      writeAuth(primary, legacy)
    } else {
      memory = legacy
    }
    return legacy
  }

  /** 令牌；未登录返回 null。 */
  fun token(context: Context): String? = auth(context)?.token

  /** GitHub 用户名（`GET /user` 拿到的 login）；未知返回 null（云编译登录不存 login）。 */
  fun login(context: Context): String? = auth(context)?.login

  /** 令牌 scope（空格分隔）；未知返回 null。 */
  fun scopes(context: Context): String? = auth(context)?.scopes

  /** 是否已配置令牌。 */
  fun hasToken(context: Context): Boolean = token(context) != null

  fun isLoggedIn(context: Context): Boolean = hasToken(context)

  /** 加密存储是否可用；false 时令牌仅在本次会话内存中有效。 */
  fun isPersistent(context: Context): Boolean = primarySlot.get(context, ::open) != null

  /**
   * 保存完整登录（Device Flow 或补全 login）。返回是否已持久化；false 时本次会话仍可用。
   */
  fun save(
    context: Context,
    token: String,
    login: String? = null,
    scopes: String? = null,
  ): Boolean {
    val cleaned = token.trim()
    if (cleaned.isEmpty()) {
      clear(context)
      return false
    }
    val auth =
      Auth(
        token = cleaned,
        login = login?.trim()?.takeIf { it.isNotEmpty() },
        scopes = scopes?.trim()?.takeIf { it.isNotEmpty() },
      )
    memory = auth
    val prefs = primarySlot.get(context, ::open) ?: return false
    return writeAuth(prefs, auth)
  }

  /** 保存 token（云编译 Device Flow / 手动 PAT）：login 置空待补全，scope 记为统一 scope。 */
  fun saveToken(
    context: Context,
    token: String,
  ) {
    save(context, token, login = null, scopes = GITHUB_OAUTH_SCOPE)
  }

  /** 退出登录：统一存储与旧存储一并清除，避免旧令牌被回退读出而「复活」。 */
  fun clear(context: Context) {
    memory = null
    primarySlot.get(context, ::open)?.let { prefs -> runCatching { prefs.edit().clear().apply() } }
    cloudSlot
      .get(context, ::open)
      ?.let { prefs -> runCatching { prefs.edit().remove(LEGACY_CLOUD_TOKEN).apply() } }
    submissionSlot
      .get(context, ::open)
      ?.let { prefs ->
        runCatching {
          prefs
            .edit()
            .remove(LEGACY_SUBMISSION_TOKEN)
            .remove(LEGACY_SUBMISSION_LOGIN)
            .remove(LEGACY_SUBMISSION_SCOPES)
            .apply()
        }
      }
  }
}
