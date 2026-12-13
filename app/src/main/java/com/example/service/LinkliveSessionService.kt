package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.FallAlertActivity
import com.example.MainActivity
import com.example.R
import com.example.data.FallTriggerLogEntry
import com.example.data.LinklivePreferences
import com.example.fall.FallDetectionState
import com.example.fall.FallDetector
import com.example.fall.FallEvent
import com.example.permissions.PermissionChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Persistent foreground service dedicated to continuous accelerometer-based fall detection,
 * running in parallel with LocationTrackingService even when the screen is off.
 */
class LinkliveSessionService : Service(), SensorEventListener {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val fallDetector = FallDetector()
    private var isSensorRegistered = false
    private var fallMonitoringDesired = true

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        createNotificationChannels()

        // Observe fall detection toggle preference in real time
        serviceScope.launch {
            LinklivePreferences(applicationContext).fallDetectionEnabled.collect { enabled ->
                fallMonitoringDesired = enabled
                if (_isRunning.value) {
                    if (enabled) {
                        startFallDetection()
                    } else {
                        stopFallDetection()
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ALERT_RESOLVED -> {
                fallDetector.enterCooldown(System.currentTimeMillis())
                _detectionState.value = fallDetector.currentState
                dismissFallAlertNotification(this)
                return START_STICKY
            }
        }

        val hasAccelerometer = accelerometer != null
        if (!hasAccelerometer) {
            Log.w(TAG, "Cannot start fall detection service without accelerometer sensor.")
            stopSelf()
            return START_NOT_STICKY
        }

        val permissionStatus = PermissionChecker.check(this)
        val notification = buildPersistentNotification(permissionStatus.hasBackgroundLocation)
        val started = startForegroundSafely(notification)
        if (!started) {
            _isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true

        if (fallMonitoringDesired) {
            startFallDetection()
        } else {
            stopFallDetection()
        }

        return START_STICKY
    }

    private fun startForegroundSafely(notification: Notification): Boolean {
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting fall detection health foreground service", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting fall detection foreground service", e)
            false
        }
    }

    private fun startFallDetection() {
        val manager = sensorManager ?: return
        val sensor = accelerometer ?: return
        if (isSensorRegistered) return

        acquirePartialWakeLock()
        fallDetector.resetToMonitoring()
        _detectionState.value = fallDetector.currentState
        val registered = manager.registerListener(
            this,
            sensor,
            SensorManager.SENSOR_DELAY_UI
        )
        isSensorRegistered = registered
        _isFallMonitoringActive.value = registered
        if (!registered) {
            releasePartialWakeLock()
            Log.w(TAG, "Failed to register accelerometer listener for fall detection.")
        }
    }

    private fun stopFallDetection() {
        if (isSensorRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            isSensorRegistered = false
        }
        _isFallMonitoringActive.value = false
        releasePartialWakeLock()
    }

    private fun acquirePartialWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Linklive::FallDetectionWakeLock"
        ).apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releasePartialWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
        wakeLock = null
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val values = event.values
        if (values.size < 3) return

        val fallEvent = fallDetector.onAccelerometerSample(
            ax = values[0],
            ay = values[1],
            az = values[2],
            timestampMs = System.currentTimeMillis()
        )
        _detectionState.value = fallDetector.currentState

        if (fallEvent != null) {
            handlePossibleFallDetected(fallEvent)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No action required
    }

    private fun handlePossibleFallDetected(fallEvent: FallEvent) {
        Log.i(
            TAG,
            "State -> ALERTED: minFreeFallG=%.2fg (%dms), peakImpactG=%.2fg, stillnessAvg=%.2fg (±%.2fg)"
                .format(
                    fallEvent.minFreeFallG,
                    fallEvent.freeFallDurationMs,
                    fallEvent.peakImpactG,
                    fallEvent.stillnessAvgG,
                    fallEvent.stillnessMaxDeviationG
                )
        )

        serviceScope.launch {
            LinklivePreferences(applicationContext).addFallTriggerLog(
                FallTriggerLogEntry(
                    timestampMs = fallEvent.timestampMs,
                    minFreeFallG = fallEvent.minFreeFallG,
                    freeFallDurationMs = fallEvent.freeFallDurationMs,
                    peakImpactG = fallEvent.peakImpactG,
                    stillnessAvgG = fallEvent.stillnessAvgG,
                    stillnessMaxDeviationG = fallEvent.stillnessMaxDeviationG
                )
            )
        }

        val alertIntent = FallAlertActivity.createIntent(
            context = this,
            startImmediateSos = false
        )

        postFallAlertNotification(alertIntent)

        runCatching {
            startActivity(alertIntent)
        }.onFailure { err ->
            Log.w(TAG, "Direct activity launch deferred to full-screen alert notification", err)
        }
    }

    private fun postFallAlertNotification(alertIntent: Intent) {
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            FALL_ALERT_REQUEST_CODE,
            alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, FALL_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_linklive)
            .setContentTitle(getString(R.string.notif_fall_title))
            .setContentText(getString(R.string.notif_fall_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.notif_fall_text)))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOngoing(true)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .build()

        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching {
            notificationManager?.notify(FALL_ALERT_NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            val ongoingChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            notificationManager.createNotificationChannel(ongoingChannel)

            val fallAlertChannel = NotificationChannel(
                FALL_ALERT_CHANNEL_ID,
                getString(R.string.notif_fall_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notif_fall_channel_desc)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
            }
            notificationManager.createNotificationChannel(fallAlertChannel)
        }
    }

    private fun buildPersistentNotification(hasBackgroundLocation: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bodyText = if (hasBackgroundLocation) {
            getString(R.string.notif_service_text_full)
        } else {
            getString(R.string.notif_service_text_foreground)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_linklive)
            .setContentTitle(getString(R.string.notif_service_title))
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    override fun onDestroy() {
        stopFallDetection()
        serviceScope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "LinkliveSessionService"
        private const val CHANNEL_ID = "linklive_session_channel"
        private const val FALL_ALERT_CHANNEL_ID = "linklive_fall_alert_channel"
        private const val NOTIFICATION_ID = 1001
        private const val FALL_ALERT_NOTIFICATION_ID = 1002
        private const val FALL_ALERT_REQUEST_CODE = 2002

        private const val ACTION_START = "com.example.service.ACTION_START"
        private const val ACTION_STOP = "com.example.service.ACTION_STOP"
        private const val ACTION_ALERT_RESOLVED = "com.example.service.ACTION_ALERT_RESOLVED"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isFallMonitoringActive = MutableStateFlow(false)
        val isFallMonitoringActive: StateFlow<Boolean> = _isFallMonitoringActive.asStateFlow()

        private val _detectionState = MutableStateFlow(FallDetectionState.MONITORING)
        val detectionState: StateFlow<FallDetectionState> = _detectionState.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, LinkliveSessionService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { error ->
                Log.w(TAG, "Unable to start LinkliveSessionService", error)
            }
        }

        fun notifyAlertResolved(context: Context) {
            dismissFallAlertNotification(context)
            if (!_isRunning.value) return
            val intent = Intent(context, LinkliveSessionService::class.java).apply {
                action = ACTION_ALERT_RESOLVED
            }
            runCatching { context.startService(intent) }
        }

        fun dismissFallAlertNotification(context: Context) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            runCatching { notificationManager?.cancel(FALL_ALERT_NOTIFICATION_ID) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LinkliveSessionService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
