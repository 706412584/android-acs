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
package com.tom.rv2ide.plugins.publish

import com.tom.rv2ide.cloudbuild.GitHubActionsClient
import com.tom.rv2ide.github.GitHubTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * GitHub OAuth **设备流**（Device Flow）授权。
 *
 * <p>复用云编译已注册的 OAuth App（[GitHubTokenStore.GITHUB_OAUTH_CLIENT_ID]）与
 * [GitHubActionsClient] 的设备流端点；scope 与统一登录一致（`repo workflow`），
 * 登录后写入统一的 [GitHubTokenStore]——云编译、插件投稿与 AI GitHub 工具共享同一登录态。
 *
 * <p><b>安全约束</b>：令牌只在 [pollAccessToken] 的返回值里出现一次，由调用方直接写进
 * 加密存储（[GitHubTokenStore]）。任何路径都不得把令牌写进日志或拼进异常消息。
 */
object GitHubAuth {
  const val CLIENT_ID: String = GitHubTokenStore.GITHUB_OAUTH_CLIENT_ID

  /** 与云编译一致的统一 scope（覆盖投稿所需的 public_repo 权限，并让登录态可互通）。 */
  const val SCOPE: String = GitHubTokenStore.GITHUB_OAUTH_SCOPE

  private val log = LoggerFactory.getLogger(GitHubAuth::class.java)

  data class DeviceCode(
    val userCode: String,
    val deviceCode: String,
    val verificationUri: String,
    val expiresInSec: Long,
    val intervalSec: Long,
  )

  val isConfigured: Boolean get() = CLIENT_ID.isNotBlank()

  /** 第一步：申请设备码。 */
  suspend fun requestDeviceCode(): Result<DeviceCode> =
    withContext(Dispatchers.IO) {
      runCatching {
        val response = GitHubActionsClient.requestDeviceCode(CLIENT_ID, SCOPE)
        DeviceCode(
          userCode = response.userCode,
          deviceCode = response.deviceCode,
          verificationUri = response.verificationUri,
          expiresInSec = response.expiresInSeconds.toLong().coerceAtLeast(60),
          intervalSec = response.interval.toLong().coerceAtLeast(1),
        )
      }
    }

  /**
   * 第二步：轮询换令牌。
   *
   * <p>`authorization_pending` / `slow_down` 走 HTTP 200，由
   * [GitHubActionsClient.pollDeviceToken] 的返回字段区分；收到 `slow_down` 时
   * 轮询间隔 +5 秒并保持。网络抖动不立刻放弃，下一轮继续试。
   */
  suspend fun pollAccessToken(
    code: DeviceCode,
    onTick: (Long) -> Unit = {},
  ): Result<String> =
    withContext(Dispatchers.IO) {
      val deadline = System.currentTimeMillis() + code.expiresInSec * 1000
      var interval = code.intervalSec.coerceAtLeast(1)

      while (System.currentTimeMillis() <= deadline) {
        val remaining = (deadline - System.currentTimeMillis()) / 1000
        onTick(remaining.coerceAtLeast(0))

        val poll =
          try {
            GitHubActionsClient.pollDeviceToken(CLIENT_ID, code.deviceCode)
          } catch (e: Exception) {
            log.warn("设备流轮询失败（下一轮重试）：{}", e.message)
            delay(interval * 1000)
            continue
          }

        if (poll.accessToken.isNotEmpty()) return@withContext Result.success(poll.accessToken)
        if (poll.error.isNotBlank()) {
          return@withContext Result.failure(IllegalStateException(poll.error))
        }
        if (poll.slowDown) interval += 5
        delay(interval * 1000)
      }
      Result.failure(IllegalStateException("授权超时，请重新登录"))
    }
}
