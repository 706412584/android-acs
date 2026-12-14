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

package com.tom.rv2ide.ubuntuservice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** 供界面层监听服务状态与日志的回调。 */
interface UbuntuServiceListener {
  fun onUbuntuServiceState(state: ServiceSupervisor.State, message: String?)

  fun onUbuntuServiceLog(line: String)
}

/**
 * 承载常驻 proot 服务的前台 Service。
 *
 * <p>界面通过 [requestStart] / [requestStop] 或绑定后调用 [requestStopFromClient] 控制；
 * 实际的重活（rootfs 安装、proot 启动、端口等待、清理）都在单线程 worker 上由
 * [ServiceSupervisor] 完成。
 */
class UbuntuServerService : Service() {

  inner class LocalBinder : Binder() {
    fun getService(): UbuntuServerService = this@UbuntuServerService
  }

  companion object {
    const val ACTION_START = "com.tom.rv2ide.ubuntuservice.action.START"
    const val ACTION_STOP = "com.tom.rv2ide.ubuntuservice.action.STOP"

    const val NOTIFICATION_ID = 1001
    private const val CHANNEL_ID = "ubuntu_service"
    private const val CHANNEL_NAME = "Ubuntu 服务"

    @JvmStatic
    fun requestStart(context: Context) {
      val intent = Intent(context, UbuntuServerService::class.java).setAction(ACTION_START)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }

    @JvmStatic
    fun requestStop(context: Context) {
      val intent = Intent(context, UbuntuServerService::class.java).setAction(ACTION_STOP)
      try {
        context.startService(intent)
      } catch (_: Exception) {
        // 服务未运行或后台启动受限时忽略即可。
      }
    }
  }

  private val binder = LocalBinder()
  private val listeners = CopyOnWriteArrayList<UbuntuServiceListener>()
  private val mainHandler = Handler(Looper.getMainLooper())
  private val supervisorLock = Any()
  private val stateLock = Any()

  private lateinit var executor: ExecutorService

  @Volatile private var supervisor: ServiceSupervisor? = null
  @Volatile private var spec: ServiceSpec? = null
  @Volatile private var specError: String? = null
  @Volatile private var foregroundActive = false

  private var serviceState: ServiceSupervisor.State = ServiceSupervisor.State.STOPPED
  private var serviceMessage: String? = null
  private var wakeLock: PowerManager.WakeLock? = null

  private val supervisorListener =
      object : ServiceSupervisor.Listener {
        override fun onState(state: ServiceSupervisor.State, message: String?) {
          updateServiceState(state, message)
        }

        override fun onLog(line: String) {
          mainHandler.post {
            for (listener in listeners) {
              try {
                listener.onUbuntuServiceLog(line)
              } catch (_: Throwable) {
                // 单个监听器异常不影响其他监听器。
              }
            }
          }
        }
      }

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    executor =
        Executors.newSingleThreadExecutor { runnable ->
          Thread(runnable, "ubuntu-service-worker").apply { isDaemon = true }
        }
    ensureSupervisor()
  }

  override fun onBind(intent: Intent?): IBinder = binder

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      if (!executor.isShutdown) {
        executor.execute { stopInternal() }
      }
      return START_NOT_STICKY
    }

    startForegroundCompat(buildNotification("准备中…"))
    foregroundActive = true
    acquireWakeLock()
    if (!executor.isShutdown) {
      executor.execute { startInternal() }
    }
    return START_NOT_STICKY
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    // 任务从最近任务里划掉时保持前台服务继续运行。
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    try {
      supervisor?.stop()
    } catch (_: Exception) {
    }
    try {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } catch (_: Exception) {
    }
    foregroundActive = false
    releaseWakeLock()
    if (this::executor.isInitialized) {
      executor.shutdownNow()
    }
    super.onDestroy()
  }

  fun currentState(): ServiceSupervisor.State = synchronized(stateLock) { serviceState }

  fun currentMessage(): String? = synchronized(stateLock) { serviceMessage }

  fun currentLog(): List<String> = supervisor?.snapshotLog() ?: emptyList()

  fun addListener(listener: UbuntuServiceListener) {
    if (!listeners.contains(listener)) {
      listeners.add(listener)
    }
  }

  fun removeListener(listener: UbuntuServiceListener) {
    listeners.remove(listener)
  }

  /** 由绑定客户端调用：把停止操作排到 worker 队列里串行执行。 */
  fun requestStopFromClient() {
    if (this::executor.isInitialized && !executor.isShutdown) {
      executor.execute { stopInternal() }
    }
  }

  private fun ensureSupervisor(): ServiceSupervisor? {
    synchronized(supervisorLock) {
      supervisor?.let { return it }
      return try {
        val text =
            assets
                .open(ServiceSpec.ASSET_PATH)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        val parsed = ServiceSpec.parse(text)
        val created = ServiceSupervisor(applicationContext, parsed)
        created.setListener(supervisorListener)
        spec = parsed
        specError = null
        supervisor = created
        created
      } catch (e: Exception) {
        specError = "读取服务配置失败：${e.message ?: e.javaClass.simpleName}"
        null
      }
    }
  }

  private fun startInternal() {
    val sup = ensureSupervisor()
    if (sup == null) {
      val message = specError ?: "读取服务配置失败"
      updateServiceState(ServiceSupervisor.State.FAILED, message)
      return
    }
    sup.start()
    val state = sup.state
    val text =
        when (state) {
          ServiceSupervisor.State.RUNNING -> "运行中（端口 ${spec?.port ?: ""}）"
          ServiceSupervisor.State.FAILED -> "启动失败：${sup.lastError ?: "未知错误"}"
          ServiceSupervisor.State.STOPPED -> "已停止"
          else -> currentMessage() ?: "处理中…"
        }
    updateNotification(text)
  }

  private fun stopInternal() {
    val sup = supervisor
    try {
      sup?.stop()
    } catch (_: Exception) {
    }
    val current = currentState()
    if (current != ServiceSupervisor.State.STOPPED || currentMessage() != "服务已停止") {
      updateServiceState(ServiceSupervisor.State.STOPPED, "服务已停止")
    }
    releaseWakeLock()
    try {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } catch (_: Exception) {
    }
    foregroundActive = false
    stopSelf()
  }

  private fun updateServiceState(state: ServiceSupervisor.State, message: String?) {
    synchronized(stateLock) {
      serviceState = state
      serviceMessage = message
    }
    if (foregroundActive) {
      updateNotification(notificationText(state, message))
    }
    mainHandler.post {
      for (listener in listeners) {
        try {
          listener.onUbuntuServiceState(state, message)
        } catch (_: Throwable) {
          // 单个监听器异常不影响其他监听器。
        }
      }
    }
  }

  private fun notificationText(state: ServiceSupervisor.State, message: String?): String =
      when (state) {
        ServiceSupervisor.State.RUNNING -> message ?: "运行中"
        ServiceSupervisor.State.FAILED -> "启动失败：${message ?: "未知错误"}"
        ServiceSupervisor.State.STOPPED -> message ?: "已停止"
        else -> message ?: "处理中…"
      }

  private fun createNotificationChannel() {
    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    if (manager == null) {
      return
    }
    val channel =
        NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            )
            .apply { setShowBadge(false) }
    manager.createNotificationChannel(channel)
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
        if (applicationInfo.icon != 0) applicationInfo.icon
        else android.R.drawable.ic_dialog_info
    val builder =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(iconRes)
            .setContentTitle("Ubuntu 服务")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)

    val immutableFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
      builder.setContentIntent(
          PendingIntent.getActivity(this, 0, launchIntent, immutableFlags)
      )
    }

    val stopIntent = Intent(this, UbuntuServerService::class.java).setAction(ACTION_STOP)
    val stopPending = PendingIntent.getService(this, 1, stopIntent, immutableFlags)
    builder.addAction(
        Notification.Action.Builder(
                android.R.drawable.ic_media_pause,
                "停止",
                stopPending,
            )
            .build()
    )
    return builder.build()
  }

  private fun updateNotification(text: String) {
    try {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
          ?: return
      manager.notify(NOTIFICATION_ID, buildNotification(text))
    } catch (_: Exception) {
      // 通知更新失败不影响服务运行。
    }
  }

  private fun acquireWakeLock() {
    try {
      if (wakeLock?.isHeld == true) {
        return
      }
      val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      val lock =
          wakeLock
              ?: power
                  .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ubuntu-service")
                  .apply { setReferenceCounted(false) }
      wakeLock = lock
      lock.acquire()
    } catch (_: Exception) {
    }
  }

  private fun releaseWakeLock() {
    try {
      val lock = wakeLock
      if (lock != null && lock.isHeld) {
        lock.release()
      }
    } catch (_: Exception) {
    }
  }
}
