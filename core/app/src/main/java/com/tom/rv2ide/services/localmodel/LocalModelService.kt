package com.tom.rv2ide.services.localmodel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import com.tom.rv2ide.R
import com.tom.rv2ide.services.localmodel.LocalModelManager.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.tom.rv2ide.resources.R as ResourcesR

class LocalModelService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val manager by lazy { LocalModelManager.get(this) }
  private val notifications get() = checkNotNull(getSystemService(NotificationManager::class.java))
  private var observed = false
  private var startId = 0
  private var generation: String? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    this.startId = startId
    val requested = intent?.getStringExtra(EXTRA_GENERATION)
    notifications.createNotificationChannel(NotificationChannel(
        CHANNEL, getString(R.string.acs_local_model), NotificationManager.IMPORTANCE_LOW))
    startForeground(ID, notification(manager.status.value))
    if (intent?.action == ACTION_STOP) {
      requested?.let(manager::stop)
    } else if (requested != null && manager.status.value.runTarget?.generation == requested) {
      generation = requested
      manager.dispatch(requested)
    }
    if (!observed) {
      observed = true
      scope.launch {
        manager.status.collect { state ->
          if (state.stage.active) {
            notifications.notify(ID, notification(state))
          } else if (!manager.status.value.stage.active) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(this@LocalModelService.startId)
          }
        }
      }
    } else if (!manager.status.value.stage.active) {
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelfResult(startId)
    }
    return START_NOT_STICKY
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    manager.stop()
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    generation?.let(manager::stop)
    scope.cancel()
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun notification(status: LocalModelManager.Status): Notification {
    val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
      PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
    }
    val stop = status.runTarget?.generation?.let { current ->
      val intent = Intent(this, LocalModelService::class.java).setAction(ACTION_STOP)
          .setData(Uri.fromParts("acs-local-model", current, null)).putExtra(EXTRA_GENERATION, current)
      PendingIntent.getService(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)
    }
    return Notification.Builder(this, CHANNEL)
        .setSmallIcon(ResourcesR.drawable.ic_launcher_notification)
        .setContentTitle(getString(R.string.acs_local_model))
        .setContentText(getString(status.stage.label))
        .setContentIntent(open)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .apply {
          if (stop != null) addAction(Notification.Action.Builder(null, getString(R.string.acs_local_stop), stop).build())
          if (status.stage == Stage.DOWNLOADING && status.total > 0) {
            setProgress(100, (status.received * 100 / status.total).toInt(), false)
          } else if (status.stage.active && status.stage != Stage.READY) setProgress(0, 0, true)
        }
        .build()
  }

  companion object {
    internal const val EXTRA_GENERATION = "localmodel.generation"
    private const val ACTION_STOP = "localmodel.stop"
    private const val CHANNEL = "acs_local_model"
    private const val ID = 17574
  }
}

internal val Stage.label: Int
  get() = when (this) {
    Stage.STOPPED -> R.string.acs_local_stopped
    Stage.CHECKING -> R.string.acs_local_checking
    Stage.RUNTIME_DOWNLOAD -> R.string.acs_local_runtime_download
    Stage.RUNTIME_INSTALL -> R.string.acs_local_runtime_install
    Stage.DOWNLOADING -> R.string.acs_local_downloading
    Stage.VERIFYING -> R.string.acs_local_verifying
    Stage.STARTING -> R.string.acs_local_starting
    Stage.READY -> R.string.acs_local_ready
    Stage.STOPPING -> R.string.acs_local_stopping
    Stage.PAUSED -> R.string.acs_local_paused
    Stage.FAILED -> R.string.acs_local_failed
  }
