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

package com.tom.rv2ide.ubuntu

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.tom.rv2ide.R
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ubuntu 常驻服务保活（前台服务 + 可选 wakelock）。
 *
 * <p>每 5 秒检查管理器里 `autoRestart=true` 且未被用户显式停止的服务；发现异常退出
 * 按 5s → 10s → … → 60s 的退避重试。没有需要看护的服务时自动 stopSelf。
 */
class UbuntuServiceKeepAliveService : Service() {

  companion object {
    const val ACTION_STOP = "com.tom.rv2ide.ubuntu.action.STOP_KEEPALIVE"
    const val CHANNEL_ID = "ubuntu_services"
    const val NOTIFICATION_ID = 17620
    private const val CHECK_INTERVAL_MS = 5_000L
    private const val MIN_BACKOFF_MS = 5_000L
    private const val MAX_BACKOFF_MS = 60_000L

    @Volatile private var running = false

    @JvmStatic
    fun start(context: Context) {
      val app = context.applicationContext
      if (running) return
      val intent = Intent(app, UbuntuServiceKeepAliveService::class.java)
      try {
        ContextCompat.startForegroundService(app, intent)
      } catch (_: Throwable) {
        // 后台启动前台服务受系统限制时忽略，下次由前台/工具调用再尝试。
      }
    }

    @JvmStatic
    fun stop(context: Context) {
      val app = context.applicationContext
      val intent = Intent(app, UbuntuServiceKeepAliveService::class.java)
      if (running) {
        try {
          app.startService(intent.setAction(ACTION_STOP))
          return
        } catch (_: Throwable) {
          // Android 8+ 后台不允许 startService 时退回 stopService。
        }
      }
      try {
        app.stopService(intent)
      } catch (_: Throwable) {
        // 忽略停止失败。
      }
    }

    @JvmStatic fun isRunning(): Boolean = running
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val stopped = AtomicBoolean(false)
  private val workerBusy = AtomicBoolean(false)
  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "ubuntu-service-keepalive").apply { isDaemon = true }
  }
  private val attempts = HashMap<String, Int>()
  private val nextRetryAt = HashMap<String, Long>()
  private var wakeLock: PowerManager.WakeLock? = null
  private var foregroundStarted = false

  private val tick =
      object : Runnable {
        override fun run() {
          if (stopped.get()) return
          if (workerBusy.compareAndSet(false, true)) {
            executor.execute {
              try {
                evaluate()
              } finally {
                workerBusy.set(false)
              }
            }
          }
          mainHandler.postDelayed(this, CHECK_INTERVAL_MS)
        }
      }

  override fun onCreate() {
    super.onCreate()
    running = true
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // 先进入前台再处理其它逻辑，避免 5 秒窗口内被系统判定超时。
    if (!foregroundStarted) {
      startForegroundCompat(
          buildNotification(getString(R.string.ubuntu_keepalive_title)))
      foregroundStarted = true
    }
    running = true
    acquireWakeLock()
    if (intent?.action == ACTION_STOP) {
      stopped.set(true)
      mainHandler.removeCallbacks(tick)
      try {
        stopForeground(STOP_FOREGROUND_REMOVE)
      } catch (_: Throwable) {
      }
      stopSelf()
      return START_NOT_STICKY
    }
    mainHandler.removeCallbacks(tick)
    mainHandler.post(tick)
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    stopped.set(true)
    mainHandler.removeCallbacks(tick)
    executor.shutdownNow()
    releaseWakeLock()
    try {
      if (foregroundStarted) {
        stopForeground(STOP_FOREGROUND_REMOVE)
      }
    } catch (_: Throwable) {
    }
    foregroundStarted = false
    running = false
    super.onDestroy()
  }

  private fun evaluate() {
    val app = applicationContext
    if (!UbuntuEnvironment.isInstalled(app)) {
      requestStop(app, "ubuntu not installed")
      return
    }
    val specs = UbuntuServiceManager.desiredAutoRestartSpecs(app)
    val now = SystemClock.elapsedRealtime()
    val activeIds = specs.map { it.id }.toSet()
    synchronized(attempts) {
      attempts.keys.retainAll(activeIds)
      nextRetryAt.keys.retainAll(activeIds)
    }
    if (specs.isEmpty()) {
      requestStop(app, "no auto-restart services")
      return
    }
    var runningCount = 0
    for (spec in specs) {
      if (stopped.get()) return
      val status = UbuntuServiceManager.status(app, spec.id)
      if (status.state == UbuntuServiceManager.State.RUNNING ||
          status.state == UbuntuServiceManager.State.STARTING) {
        runningCount++
        synchronized(attempts) {
          attempts.remove(spec.id)
          nextRetryAt.remove(spec.id)
        }
        continue
      }
      val next = synchronized(attempts) { nextRetryAt[spec.id] ?: 0L }
      if (next == 0L) {
        // 首次发现服务不在运行：至少等一个最小退避窗口，避免立即打转。
        synchronized(attempts) { nextRetryAt[spec.id] = now + MIN_BACKOFF_MS }
        continue
      }
      if (now < next) continue
      val restarted = UbuntuServiceManager.restartAutoService(app, spec)
      val success = restarted.state == UbuntuServiceManager.State.RUNNING
      synchronized(attempts) {
        if (success) {
          attempts.remove(spec.id)
          nextRetryAt.remove(spec.id)
        } else {
          val count = (attempts[spec.id] ?: 0) + 1
          attempts[spec.id] = count
          nextRetryAt[spec.id] = SystemClock.elapsedRealtime() + backoffDelayMs(count)
        }
      }
      if (success) runningCount++
      runCatching {
        UbuntuAuditLog.record(
            app,
            "service_keepalive_restart",
            "${spec.id} success=$success state=${restarted.state}",
            success,
        )
      }
    }
    updateNotificationCount(runningCount, specs.size)
  }

  private fun backoffDelayMs(failedAttempts: Int): Long {
    val shift = (failedAttempts - 1).coerceIn(0, 4)
    return minOf(MAX_BACKOFF_MS, MIN_BACKOFF_MS shl shift)
  }

  private fun requestStop(app: Context, reason: String) {
    runCatching { UbuntuAuditLog.record(app, "service_keepalive_stop", reason, true) }
    mainHandler.post {
      if (stopped.compareAndSet(false, true)) {
        mainHandler.removeCallbacks(tick)
        try {
          stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        stopSelf()
      }
    }
  }

  private fun updateNotificationCount(runningCount: Int, total: Int) {
    val text = getString(R.string.ubuntu_keepalive_text_count, runningCount, total)
    mainHandler.post {
      if (stopped.get() || !foregroundStarted) return@post
      runCatching {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification(text))
      }
    }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      val channel =
          NotificationChannel(
                  CHANNEL_ID,
                  getString(R.string.ubuntu_keepalive_channel_name),
                  NotificationManager.IMPORTANCE_LOW,
              )
              .apply {
                description = getString(R.string.ubuntu_keepalive_channel_desc)
                setShowBadge(false)
              }
      manager.createNotificationChannel(channel)
    }
  }

  private fun startForegroundCompat(notification: Notification) {
    if (Build.VERSION.SDK_INT >= 34) {
      startForeground(
          NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun buildNotification(text: String): Notification {
    val iconRes =
        if (applicationInfo.icon != 0) applicationInfo.icon else android.R.drawable.ic_dialog_info
    val builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          Notification.Builder(this, CHANNEL_ID)
        } else {
          Notification.Builder(this)
        }
    builder
        .setSmallIcon(iconRes)
        .setContentTitle(getString(R.string.ubuntu_keepalive_title))
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(Notification.CATEGORY_SERVICE)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
      builder.setContentIntent(PendingIntent.getActivity(this, 0, launchIntent, flags))
    }
    val stopIntent =
        Intent(this, UbuntuServiceKeepAliveService::class.java).setAction(ACTION_STOP)
    val stopPending = PendingIntent.getService(this, 1, stopIntent, flags)
    builder.addAction(
        Notification.Action.Builder(
                android.R.drawable.ic_media_pause,
                getString(R.string.ubuntu_keepalive_stop),
                stopPending,
            )
            .build())
    return builder.build()
  }

  private fun acquireWakeLock() {
    try {
      if (wakeLock?.isHeld == true) return
      val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      val lock =
          wakeLock
              ?: power
                  .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ubuntu-services")
                  .apply { setReferenceCounted(false) }
      wakeLock = lock
      lock.acquire()
    } catch (_: Throwable) {
    }
  }

  private fun releaseWakeLock() {
    try {
      val lock = wakeLock
      if (lock != null && lock.isHeld) {
        lock.release()
      }
    } catch (_: Throwable) {
    }
  }
}
