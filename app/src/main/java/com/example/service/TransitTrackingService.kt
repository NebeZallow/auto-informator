package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.logging.AppLogger
import com.example.domain.model.TrackingTelemetry
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Полноценный ForegroundService для работы при выключенном экране (телефон в кармане):
 * - Типы `mediaPlayback` и `dataSync`.
 * - Удерживает `PARTIAL_WAKE_LOCK`, чтобы не прерывались опросы ЦДС и потоковый AudioTrack.
 * - Показывает постоянную карточку в шторке с текущей/следующей остановкой и кнопкой «Стоп».
 */
@AndroidEntryPoint
class TransitTrackingService : Service() {

  @Inject lateinit var controller: TransitTrackingController
  @Inject lateinit var logger: AppLogger

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var observerJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null

  companion object {
    const val CHANNEL_ID = "kirov_transit_tracking_channel"
    const val NOTIFICATION_ID = 4301
    const val ACTION_START = "com.example.action.START_TRACKING"
    const val ACTION_STOP = "com.example.action.STOP_TRACKING"

    fun start(context: Context) {
      val intent = Intent(context, TransitTrackingService::class.java).apply {
        action = ACTION_START
      }
      ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
      val intent = Intent(context, TransitTrackingService::class.java).apply {
        action = ACTION_STOP
      }
      context.startService(intent)
    }
  }

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      logger.info("Service", "Получена команда «Стоп» из уведомления")
      stopEverything()
      return START_NOT_STICKY
    }

    acquireWakeLock()
    val initialNotification = buildNotification(controller.telemetry.value)
    val serviceTypes =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
      } else {
        0
      }

    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      initialNotification,
      serviceTypes,
    )

    controller.startTrackingLoop()
    observeTelemetryForNotification()
    logger.info("Service", "ForegroundService запущен (mediaPlayback|dataSync + PARTIAL_WAKE_LOCK)")
    return START_STICKY
  }

  private fun observeTelemetryForNotification() {
    observerJob?.cancel()
    observerJob =
      serviceScope.launch {
        controller.telemetry.collect { telemetry ->
          if (!telemetry.isTracking) return@collect
          val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
          manager.notify(NOTIFICATION_ID, buildNotification(telemetry))
        }
      }
  }

  private fun buildNotification(telemetry: TrackingTelemetry): Notification {
    val openAppIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val contentPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openAppIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent =
      Intent(this, TransitTrackingService::class.java).apply {
        action = ACTION_STOP
      }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        1,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val routeLabel =
      telemetry.selectedRoute?.let { "${it.transportType.labelRu} №${it.number}" }
        ?: "Транспорт Кирова"
    val currentStopName = telemetry.currentStop?.name ?: "Определяется"
    val nextStopName = telemetry.nextStop?.name ?: "—"
    val distMeters = telemetry.distanceToTargetMeters.toInt()

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle("$routeLabel • $currentStopName")
      .setContentText("Следующая: $nextStopName (${distMeters} м • ${telemetry.connectionStatus.labelRu})")
      .setStyle(
        NotificationCompat.BigTextStyle().bigText(
          "Остановка: $currentStopName\nСледующая: $nextStopName ($distMeters м)\nРежим: ${telemetry.connectionStatus.labelRu}"
        )
      )
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
      .setContentIntent(contentPendingIntent)
      .addAction(
        android.R.drawable.ic_media_pause,
        getString(R.string.action_stop_tracking),
        stopPendingIntent,
      )
      .build()
  }

  private fun acquireWakeLock() {
    if (wakeLock?.isHeld == true) return
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    wakeLock =
      pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KirovAutoinformator::TransitWakeLock").apply {
        setReferenceCounted(false)
        acquire(6 * 60 * 60 * 1000L) // До 6 часов непрерывного рейса
      }
    logger.dsp("WakeLock", "PARTIAL_WAKE_LOCK захвачен")
  }

  private fun releaseWakeLock() {
    runCatching {
      if (wakeLock?.isHeld == true) {
        wakeLock?.release()
        logger.dsp("WakeLock", "PARTIAL_WAKE_LOCK освобождён")
      }
    }
    wakeLock = null
  }

  private fun stopEverything() {
    observerJob?.cancel()
    controller.stopTrackingLoop()
    releaseWakeLock()
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  override fun onDestroy() {
    observerJob?.cancel()
    serviceScope.cancel()
    releaseWakeLock()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.notification_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = getString(R.string.notification_channel_desc)
          setShowBadge(false)
        }
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.createNotificationChannel(channel)
    }
  }
}
