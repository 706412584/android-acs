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

package com.tom.rv2ide.quickbuild

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import androidx.core.content.FileProvider
import com.tom.rv2ide.quickbuild.service.provision.InstallBroadcast
import com.tom.rv2ide.quickbuild.service.provision.InstallLaunchResult
import com.tom.rv2ide.utils.ApkInstaller
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Quick Build 专用的安装结果广播接收器（不导出）。
 *
 * <p>与 Standard Run 的 [com.tom.rv2ide.services.InstallationResultReceiver] 分开：后者把结果
 * 投到 EventBus，编辑器会据此弹 Snackbar 并按偏好自动启动 App（会与 Quick Build 会话自己的
 * 启动/切换冲突）。Quick Build 只把 PackageInstaller 的真实裁决交给等待中的会话。
 */
class QuickBuildInstallReceiver : BroadcastReceiver() {
  private val log = LoggerFactory.getLogger("QB-InstallSession")

  override fun onReceive(
      context: Context,
      intent: Intent,
  ) {
    launchConfirmationIfNeeded(context, intent)
    QuickBuildInstallBroadcasts.emit(intent)
  }

  /**
   * 系统回 `STATUS_PENDING_USER_ACTION` 时把确认 Intent 交给应用启动；不启动就永远没有
   * 安装确认界面（MIUI 走 intent 回退不经过这里，API 30+ 非 MIUI 设备需要这一步）。
   */
  private fun launchConfirmationIfNeeded(
      context: Context,
      intent: Intent,
  ) {
    val extras = intent.extras ?: return
    if (extras.getInt(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        != PackageInstaller.STATUS_PENDING_USER_ACTION) {
      return
    }
    @Suppress("DEPRECATION")
    val confirm = extras.get(Intent.EXTRA_INTENT) as? Intent ?: return
    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(confirm) }
        .onFailure { log.warn("Could not launch Quick Build install confirmation", it) }
  }
}

/**
 * 进程级安装广播流：把 [QuickBuildInstallReceiver] 收到的 Intent 映射为 [InstallBroadcast]。
 */
object QuickBuildInstallBroadcasts {
  private val log = LoggerFactory.getLogger("QB-InstallBroadcasts")

  private val _broadcasts = MutableSharedFlow<InstallBroadcast>(extraBufferCapacity = 16)
  val broadcasts: SharedFlow<InstallBroadcast> = _broadcasts

  fun emit(intent: Intent?) {
    val extras = intent?.extras ?: return
    val code = extras.getInt(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
    if (code == Int.MIN_VALUE) return
    val status =
        when {
          code == PackageInstaller.STATUS_SUCCESS -> InstallBroadcast.Status.SUCCESS
          code == PackageInstaller.STATUS_PENDING_USER_ACTION ->
              InstallBroadcast.Status.PENDING_USER_ACTION
          code == PackageInstaller.STATUS_FAILURE_ABORTED -> InstallBroadcast.Status.ABORTED
          code >= PackageInstaller.STATUS_FAILURE -> InstallBroadcast.Status.FAILURE
          else -> InstallBroadcast.Status.OTHER
        }
    val sessionId =
        extras
            .getInt(PackageInstaller.EXTRA_SESSION_ID, Int.MIN_VALUE)
            .takeIf { it != Int.MIN_VALUE }
    val emitted =
        _broadcasts.tryEmit(
            InstallBroadcast(
                packageName = extras.getString(PackageInstaller.EXTRA_PACKAGE_NAME),
                status = status,
                message = extras.getString(PackageInstaller.EXTRA_STATUS_MESSAGE),
                sessionId = sessionId,
            ),
        )
    if (!emitted) {
      log.warn("Quick Build install broadcast dropped (buffer full): status={}", status)
    }
  }
}

/**
 * 启动一次 Quick Build 的 APK 安装会话（[PackageInstaller]），或 MIUI 上回退到 intent 安装。
 *
 * <p>ACS 原有 [ApkInstaller.installApk] 用编辑器 Activity 绑定的广播/EventBus 流程，不能
 * await 裁决；这里用独立的 [QuickBuildInstallReceiver] 把 verdict 交给
 * [com.tom.rv2ide.quickbuild.service.provision.ProxyAppInstaller]。失败路径与 CoGo
 * `ApkInstaller.installApkSession` 一致：会话配额耗尽 -> [InstallLaunchResult.TooManySessions]，
 * 其它失败 -> [InstallLaunchResult.Failed]。
 */
object QuickBuildInstallSession {
  private val log = LoggerFactory.getLogger("QB-InstallSession")
  private const val INSTALL_REQUEST_CODE = 2317
  private const val INSTALL_ACTION_SUFFIX = ".quickbuild.INSTALL_PACKAGE"

  private fun installSender(context: Context): IntentSender {
    val intent = Intent(context, QuickBuildInstallReceiver::class.java)
    intent.action = "${context.packageName}$INSTALL_ACTION_SUFFIX"
    return PendingIntent.getBroadcast(
            context,
            INSTALL_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        .intentSender
  }

  /** 启动安装会话；APK 合法性/拷贝在 IO 线程完成。 */
  suspend fun launch(
      context: Context,
      apk: File,
  ): InstallLaunchResult {
    val isValid =
        withContext(Dispatchers.IO) {
          apk.exists() && apk.isFile && apk.extension.equals("apk", ignoreCase = true)
        }
    if (!isValid) {
      log.error("File is not an APK: {}", apk)
      return InstallLaunchResult.Failed
    }

    if (ApkInstaller.isMiui()) {
      log.warn("MIUI device: falling back to intent-based installer (no broadcast verdict)")
      return if (installUsingIntent(context, apk)) {
        InstallLaunchResult.Started(sessionId = null)
      } else {
        InstallLaunchResult.Failed
      }
    }

    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    val sessionId =
        try {
          installer.createSession(params)
        } catch (e: Exception) {
          if (isTooManySessions(e)) {
            log.warn("PackageInstaller refused a session: active session quota exhausted", e)
            InstallLaunchResult.TooManySessions
          } else {
            log.error("Could not create install session", e)
            InstallLaunchResult.Failed
          }
        }.let { result ->
          if (result is Int) result else return result as InstallLaunchResult
        }

    val session =
        try {
          installer.openSession(sessionId)
        } catch (e: Exception) {
          log.error("Could not open install session {}", sessionId, e)
          runCatching { installer.abandonSession(sessionId) }
          return InstallLaunchResult.Failed
        }

    try {
      withContext(Dispatchers.IO) {
        val length = apk.length()
        if (length == 0L) throw IOException("File is empty (has length 0)")
        session.openWrite(apk.name, 0, length).use { out ->
          apk.inputStream().use { input -> input.copyTo(out) }
          session.fsync(out)
        }
      }
      session.commit(installSender(context))
      log.info("Committed Quick Build install session {} for {}", sessionId, apk)
      return InstallLaunchResult.Started(sessionId)
    } catch (e: Exception) {
      log.error("Quick Build install session {} failed before commit", sessionId, e)
      runCatching { session.abandon() }
      return InstallLaunchResult.Failed
    }
  }

  /** Abandons one session if still active; safe after success/failure. */
  fun abandonSession(
      context: Context,
      sessionId: Int,
  ): Boolean {
    return try {
      context.packageManager.packageInstaller.abandonSession(sessionId)
      true
    } catch (e: Exception) {
      log.debug("Session {} already finalized or could not be abandoned", sessionId, e)
      false
    }
  }

  /** Abandons every active session owned by this app; used as the stale-session sweep. */
  fun abandonMySessions(
      context: Context,
      onBeforeAbandon: (Int) -> Unit = {},
  ): Int {
    val installer = context.packageManager.packageInstaller
    var abandoned = 0
    runCatching {
          for (info in installer.mySessions) {
            onBeforeAbandon(info.sessionId)
            if (abandonSession(context, info.sessionId)) {
              abandoned++
            }
          }
        }
        .onFailure { log.warn("Could not sweep Quick Build install sessions", it) }
    return abandoned
  }

  private fun installUsingIntent(
      context: Context,
      apk: File,
  ): Boolean {
    return try {
      @Suppress("DEPRECATION")
      val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
      val authority = "${context.packageName}.providers.fileprovider"
      val uri = FileProvider.getUriForFile(context, authority, apk)
      intent.setDataAndType(uri, "application/vnd.android.package-archive")
      intent.flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
      context.startActivity(intent)
      true
    } catch (e: Exception) {
      log.warn("Failed to start installation intent", e)
      false
    }
  }

  private fun isTooManySessions(e: Exception): Boolean {
    val message = e.message ?: return false
    return message.contains("too many", ignoreCase = true) ||
        message.contains("active sessions", ignoreCase = true)
  }
}
