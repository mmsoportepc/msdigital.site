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
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import com.example.FallAlertActivity
import com.example.MainActivity
import com.example.R
import com.example.data.LinklivePreferences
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
 * Persistent foreground service running GPS tracking and continuous accelerometer-based
 * fall detection in parallel, even when the screen is off or Linklive is in the background.
 */
class LinkliveSessionService : Service(), SensorEventListener {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val activeProviders = mutableListOf<String>()
    private val fallDetector = FallDetector()
    private var isSensorRegistered = false
    private var fallMonitoringDesired = true

    private val locationListener = LocationListenerCompat { location ->
        _lastLocation.value = location
        runCatching { CookieManager.getInstance().flush() }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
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
                fallDetector.startCooldown(System.currentTimeMillis())
                dismissFallAlertNotification(this)
                return START_STICKY
            }
        }

        val permissionStatus = PermissionChecker.check(this)
        val hasAccelerometer = accelerometer != null

        if (!permissionStatus.hasForegroundLocation && !hasAccelerometer) {
            Log.w(TAG, "Cannot start safety service without location permission or accelerometer.")
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildPersistentNotification(permissionStatus.hasBackgroundLocation)
        val started = startForegroundSafely(notification, permissionStatus.hasForegroundLocation)
        if (!started) {
            _isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true

        if (permissionStatus.hasForegroundLocation) {
            startLocationUpdates()
        }

        if (fallMonitoringDesired && hasAccelerometer) {
            startFallDetection()
        } else {
            stopFallDetection()
        }

        return START_STICKY
    }

    private fun startForegroundSafely(
        notification: Notification,
        hasLocationPermission: Boolean
    ): Boolean {
        val primaryType = computeForegroundServiceType(
            includeLocation = hasLocationPermission,
            includeHealth = true
        )
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, primaryType)
            return true
        } catch (e: SecurityException) {
            Log.w(TAG, "Primary foreground service type rejected, retrying fallback type", e)
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting foreground service with primary type", e)
        }

        // Fallback: try location-only if location permission is granted, else health-only
        if (hasLocationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
                return true
            } catch (e: Exception) {
                Log.e(TAG, "Fallback location foreground service failed", e)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                )
                return true
            } catch (e: Exception) {
                Log.e(TAG, "Fallback health foreground service failed", e)
            }
        }

        return false
    }

    private fun computeForegroundServiceType(
        includeLocation: Boolean,
        includeHealth: Boolean
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        var type = 0
        if (includeLocation) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        if (includeHealth && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        }
        return type
    }

    private fun startFallDetection() {
        val manager = sensorManager ?: return
        val sensor = accelerometer ?: return
        if (isSensorRegistered) return

        acquirePartialWakeLock()
        fallDetector.reset()
        val registered = manager.registerListener(
            this,
            sensor,
            SensorManager.SENSOR_DELAY_NORMAL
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
            "Possible fall detected: peakG=${fallEvent.peakImpactG}, " +
                "stdDev=${fallEvent.postImpactStdDevMs2}, mean=${fallEvent.postImpactMeanMs2}"
        )

        val alertIntent = FallAlertActivity.createIntent(
            context = this,
            startImmediateSos = false
        )

        // 1. Post high-priority Full-Screen Intent notification so Android wakes lock screen
        postFallAlertNotification(alertIntent)

        // 2. Also launch directly when allowed so foreground users see "¿Estás bien?" immediately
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

    private fun startLocationUpdates() {
        val manager = locationManager ?: return
        stopLocationUpdates()

        val request = LocationRequestCompat.Builder(LOCATION_INTERVAL_MS)
            .setMinUpdateIntervalMillis(LOCATION_MIN_INTERVAL_MS)
            .setMinUpdateDistanceMeters(LOCATION_MIN_DISTANCE_M)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .build()

        val candidateProviders = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }

        for (provider in candidateProviders) {
            if (!LocationManagerCompat.hasProvider(manager, provider)) continue
            try {
                LocationManagerCompat.requestLocationUpdates(
                    manager,
                    provider,
                    request,
                    locationListener,
                    Looper.getMainLooper()
                )
                activeProviders.add(provider)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    provider == LocationManager.FUSED_PROVIDER
                ) {
                    break
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing location permission for provider $provider", e)
            } catch (e: Exception) {
                Log.w(TAG, "Failed requesting updates from provider $provider", e)
            }
        }
    }

    private fun stopLocationUpdates() {
        val manager = locationManager ?: return
        if (activeProviders.isNotEmpty()) {
            try {
                LocationManagerCompat.removeUpdates(manager, locationListener)
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing location permission when removing updates", e)
            } catch (e: Exception) {
                Log.w(TAG, "Error removing location updates", e)
            }
            activeProviders.clear()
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
        stopLocationUpdates()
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

        private const val LOCATION_INTERVAL_MS = 30_000L
        private const val LOCATION_MIN_INTERVAL_MS = 15_000L
        private const val LOCATION_MIN_DISTANCE_M = 10f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isFallMonitoringActive = MutableStateFlow(false)
        val isFallMonitoringActive: StateFlow<Boolean> = _isFallMonitoringActive.asStateFlow()

        private val _lastLocation = MutableStateFlow<Location?>(null)
        val lastLocation: StateFlow<Location?> = _lastLocation.asStateFlow()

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
