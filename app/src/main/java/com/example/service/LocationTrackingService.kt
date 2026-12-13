package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.LinklivePreferences
import com.example.network.LocationApiClient
import com.example.permissions.PermissionChecker
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Dedicated Foreground Service (type: location) that natively obtains GPS updates
 * via FusedLocationProviderClient every 5 minutes or on significant movement (>= 50 m)
 * and sends them directly to Linklive's server, completely independent of WebView or screen state.
 */
class LocationTrackingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var connectivityManager: ConnectivityManager? = null
    private var currentFixCancellation: CancellationTokenSource? = null
    private var isLocationUpdatesActive = false
    private var isNetworkCallbackRegistered = false

    private var lastDispatchedLocation: Location? = null
    private var lastDispatchedElapsedMs: Long = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            handleLocationReceived(location)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            serviceScope.launch {
                val outcome = LocationApiClient.flushPendingLocations(applicationContext)
                _pendingQueueSize.value = outcome.pendingQueueSize
                outcome.lastSuccessTimestampMs?.let { _lastSyncTimestampMs.value = it }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        createNotificationChannel()

        serviceScope.launch {
            val prefs = LinklivePreferences(applicationContext)
            _pendingQueueSize.value = prefs.getPendingLocations().size
            prefs.lastLocationSyncMs.collect { ts ->
                if (ts > 0L) {
                    _lastSyncTimestampMs.value = ts
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val permissionStatus = PermissionChecker.check(this)
        if (!permissionStatus.hasForegroundLocation) {
            Log.w(TAG, "Cannot start LocationTrackingService without location permission.")
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildPersistentNotification(permissionStatus.hasBackgroundLocation)
        val started = startForegroundSafely(notification)
        if (!started) {
            _isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        registerConnectivityRetryCallback()
        startFusedLocationUpdates()

        if (intent?.action == ACTION_SYNC_NOW || lastDispatchedLocation == null) {
            requestImmediateLocationFix()
        }

        return START_STICKY
    }

    private fun startForegroundSafely(notification: Notification): Boolean {
        return try {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting location foreground service", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting location foreground service", e)
            false
        }
    }

    private fun startFusedLocationUpdates() {
        if (isLocationUpdatesActive) return

        val locationRequest = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            LOCATION_INTERVAL_MS
        )
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
            .setWaitForAccurateLocation(false)
            .build()

        try {
            fusedLocationClient.requestLocationUpdates(
                locationRequest,
                locationCallback,
                Looper.getMainLooper()
            )
            isLocationUpdatesActive = true
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing location permission for FusedLocationProviderClient", e)
            isLocationUpdatesActive = false
        } catch (e: Exception) {
            Log.e(TAG, "Failed requesting fused location updates", e)
            isLocationUpdatesActive = false
        }
    }

    private fun requestImmediateLocationFix() {
        currentFixCancellation?.cancel()
        val cancellation = CancellationTokenSource()
        currentFixCancellation = cancellation

        try {
            fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                cancellation.token
            ).addOnSuccessListener { location ->
                if (location != null) {
                    handleLocationReceived(location)
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing location permission for immediate fix", e)
        } catch (e: Exception) {
            Log.w(TAG, "Failed requesting immediate location fix", e)
        }
    }

    private fun handleLocationReceived(location: Location) {
        _lastLocation.value = location
        runCatching { CookieManager.getInstance().flush() }

        val nowElapsed = SystemClock.elapsedRealtime()
        val previous = lastDispatchedLocation
        val elapsedSinceLastSend = nowElapsed - lastDispatchedElapsedMs
        val movedDistanceMeters = previous?.distanceTo(location) ?: Float.MAX_VALUE

        val shouldSend = previous == null ||
            elapsedSinceLastSend >= (LOCATION_INTERVAL_MS - INTERVAL_TOLERANCE_MS) ||
            movedDistanceMeters >= SIGNIFICANT_DISPLACEMENT_METERS

        if (!shouldSend) return

        lastDispatchedLocation = location
        lastDispatchedElapsedMs = nowElapsed

        serviceScope.launch {
            val outcome = LocationApiClient.sendOrQueueLocation(applicationContext, location)
            _pendingQueueSize.value = outcome.pendingQueueSize
            outcome.lastSuccessTimestampMs?.let { _lastSyncTimestampMs.value = it }
        }
    }

    private fun registerConnectivityRetryCallback() {
        if (isNetworkCallbackRegistered) return
        val manager = connectivityManager ?: return
        try {
            manager.registerDefaultNetworkCallback(networkCallback)
            isNetworkCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network retry callback", e)
        }

        // Also flush queued points right away if connectivity is already present
        val activeNetwork = manager.activeNetwork
        val capabilities = activeNetwork?.let { manager.getNetworkCapabilities(it) }
        if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
            serviceScope.launch {
                val outcome = LocationApiClient.flushPendingLocations(applicationContext)
                _pendingQueueSize.value = outcome.pendingQueueSize
                outcome.lastSuccessTimestampMs?.let { _lastSyncTimestampMs.value = it }
            }
        }
    }

    private fun unregisterConnectivityRetryCallback() {
        if (!isNetworkCallbackRegistered) return
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
        isNetworkCallbackRegistered = false
    }

    private fun stopFusedLocationUpdates() {
        currentFixCancellation?.cancel()
        currentFixCancellation = null
        if (isLocationUpdatesActive) {
            runCatching {
                fusedLocationClient.removeLocationUpdates(locationCallback)
            }
            isLocationUpdatesActive = false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_location_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_location_channel_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.createNotificationChannel(channel)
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
            getString(R.string.notif_location_text_full)
        } else {
            getString(R.string.notif_location_text_foreground)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_linklive)
            .setContentTitle(getString(R.string.notif_location_title))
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
        stopFusedLocationUpdates()
        unregisterConnectivityRetryCallback()
        serviceScope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "LocationTrackingService"
        private const val CHANNEL_ID = "linklive_location_channel"
        private const val NOTIFICATION_ID = 1003

        private const val ACTION_START = "com.example.service.LOCATION_ACTION_START"
        private const val ACTION_SYNC_NOW = "com.example.service.LOCATION_ACTION_SYNC_NOW"
        private const val ACTION_STOP = "com.example.service.LOCATION_ACTION_STOP"

        /** Intervalo principal de actualización para equilibrar batería y seguridad (5 minutos). */
        const val LOCATION_INTERVAL_MS = 5 * 60 * 1000L

        /** Intervalo mínimo aceptado si el sistema entrega lecturas por movimiento antes de 5 min. */
        private const val MIN_UPDATE_INTERVAL_MS = 60 * 1000L

        /** Margen de tolerancia temporal para no descartar entregas de FusedLocationProvider. */
        private const val INTERVAL_TOLERANCE_MS = 20 * 1000L

        /** Desplazamiento significativo (en metros) para enviar ubicación inmediata aunque falten minutos. */
        const val SIGNIFICANT_DISPLACEMENT_METERS = 50f

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _lastLocation = MutableStateFlow<Location?>(null)
        val lastLocation: StateFlow<Location?> = _lastLocation.asStateFlow()

        private val _lastSyncTimestampMs = MutableStateFlow(0L)
        val lastSyncTimestampMs: StateFlow<Long> = _lastSyncTimestampMs.asStateFlow()

        private val _pendingQueueSize = MutableStateFlow(0)
        val pendingQueueSize: StateFlow<Int> = _pendingQueueSize.asStateFlow()

        fun start(context: Context, syncNow: Boolean = false) {
            if (!PermissionChecker.check(context).hasForegroundLocation) return
            val intent = Intent(context, LocationTrackingService::class.java).apply {
                action = if (syncNow) ACTION_SYNC_NOW else ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { error ->
                Log.w(TAG, "Unable to start LocationTrackingService", error)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }
    }
}
