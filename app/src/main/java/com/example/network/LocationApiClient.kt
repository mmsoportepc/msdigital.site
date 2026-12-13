package com.example.network

import android.content.Context
import android.location.Location
import android.util.Log
import android.webkit.CookieManager
import com.example.data.LinklivePreferences
import com.example.data.PendingLocationEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class LocationSyncOutcome(
    val uploadedNow: Boolean,
    val pendingQueueSize: Int,
    val lastSuccessTimestampMs: Long?
)

/**
 * Native HTTP client responsible for sending GPS coordinates directly to Linklive's backend
 * without relying on WebView or JavaScript, plus an offline retry queue for poor-signal areas.
 */
object LocationApiClient {

    private const val TAG = "LocationApiClient"
    const val UPDATE_LOCATION_ENDPOINT = "https://msdigital.site/linklive/api/actualizar_ubicacion.php"
    private const val LINKLIVE_BASE_URL = "https://msdigital.site"
    private const val IMMEDIATE_RETRY_ATTEMPTS = 2

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val queueMutex = Mutex()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Flushes any previously queued offline locations, then uploads [location].
     * If the upload fails due to missing signal or server error, stores it in the persistent queue
     * so it will be sent automatically as soon as connectivity returns.
     */
    suspend fun sendOrQueueLocation(
        context: Context,
        location: Location
    ): LocationSyncOutcome = withContext(Dispatchers.IO) {
        queueMutex.withLock {
            val preferences = LinklivePreferences(context)
            val credentials = resolveSessionCredentials(preferences)

            // 1. Flush any older queued locations first so history stays chronological
            val remainingAfterFlush = flushQueueLocked(preferences, credentials)
            val newEntry = PendingLocationEntry(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = location.accuracy,
                timestampMs = if (location.time > 0L) location.time else System.currentTimeMillis()
            )

            // If older points could not be flushed (still offline), queue the new point immediately
            if (remainingAfterFlush.isNotEmpty()) {
                val queueCount = preferences.enqueuePendingLocation(newEntry)
                return@withLock LocationSyncOutcome(
                    uploadedNow = false,
                    pendingQueueSize = queueCount,
                    lastSuccessTimestampMs = null
                )
            }

            // 2. Upload current location with brief immediate retry for transient blips
            val sent = postWithImmediateRetry(newEntry, credentials)
            if (sent) {
                val now = System.currentTimeMillis()
                preferences.setLastLocationSyncMs(now)
                LocationSyncOutcome(
                    uploadedNow = true,
                    pendingQueueSize = 0,
                    lastSuccessTimestampMs = now
                )
            } else {
                val queueCount = preferences.enqueuePendingLocation(newEntry)
                LocationSyncOutcome(
                    uploadedNow = false,
                    pendingQueueSize = queueCount,
                    lastSuccessTimestampMs = null
                )
            }
        }
    }

    /**
     * Retries sending all queued offline locations (called when network connectivity recovers).
     */
    suspend fun flushPendingLocations(context: Context): LocationSyncOutcome =
        withContext(Dispatchers.IO) {
            queueMutex.withLock {
                val preferences = LinklivePreferences(context)
                val initialQueue = preferences.getPendingLocations()
                if (initialQueue.isEmpty()) {
                    return@withLock LocationSyncOutcome(
                        uploadedNow = false,
                        pendingQueueSize = 0,
                        lastSuccessTimestampMs = null
                    )
                }

                val credentials = resolveSessionCredentials(preferences)
                val remaining = flushQueueLocked(preferences, credentials)
                val flushedAny = remaining.size < initialQueue.size
                val now = if (flushedAny) System.currentTimeMillis() else null
                if (now != null) {
                    preferences.setLastLocationSyncMs(now)
                }

                LocationSyncOutcome(
                    uploadedNow = flushedAny,
                    pendingQueueSize = remaining.size,
                    lastSuccessTimestampMs = now
                )
            }
        }

    private suspend fun flushQueueLocked(
        preferences: LinklivePreferences,
        credentials: SessionCredentials
    ): List<PendingLocationEntry> {
        val pending = preferences.getPendingLocations()
        if (pending.isEmpty()) return emptyList()

        val remaining = mutableListOf<PendingLocationEntry>()
        var stopFlushing = false

        for (entry in pending) {
            if (stopFlushing) {
                remaining.add(entry)
                continue
            }

            val success = postSingleLocation(entry, credentials)
            if (!success) {
                stopFlushing = true
                remaining.add(entry)
            }
        }

        preferences.replacePendingLocations(remaining)
        return remaining
    }

    private suspend fun postWithImmediateRetry(
        entry: PendingLocationEntry,
        credentials: SessionCredentials
    ): Boolean {
        for (attempt in 1..IMMEDIATE_RETRY_ATTEMPTS) {
            if (postSingleLocation(entry, credentials)) {
                return true
            }
            if (attempt < IMMEDIATE_RETRY_ATTEMPTS) {
                delay(1_200L)
            }
        }
        return false
    }

    private fun postSingleLocation(
        entry: PendingLocationEntry,
        credentials: SessionCredentials
    ): Boolean {
        val payload = JSONObject().apply {
            put("latitud", entry.latitude)
            put("longitud", entry.longitude)
            put("usuario_id", credentials.userId)
            put("token", credentials.token)
            put("precision", entry.accuracyMeters.toDouble())
            put("timestamp", entry.timestampMs)
        }.toString()

        return try {
            val requestBuilder = Request.Builder()
                .url(UPDATE_LOCATION_ENDPOINT)
                .post(payload.toRequestBody(jsonMediaType))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=utf-8")

            if (credentials.cookieHeader.isNotBlank()) {
                requestBuilder.header("Cookie", credentials.cookieHeader)
            }
            if (credentials.token.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer ${credentials.token}")
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (response.isSuccessful) {
                    true
                } else {
                    Log.w(TAG, "Location upload failed with HTTP ${response.code}")
                    false
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Location upload failed due to network error: ${e.message}")
            false
        }
    }

    private suspend fun resolveSessionCredentials(
        preferences: LinklivePreferences
    ): SessionCredentials {
        val cookieHeader = runCatching {
            CookieManager.getInstance().getCookie(LINKLIVE_BASE_URL)
                ?: CookieManager.getInstance().getCookie(UPDATE_LOCATION_ENDPOINT)
                ?: ""
        }.getOrDefault("")

        val savedToken = runCatching { preferences.getSavedAuthToken() }.getOrDefault("")
        val savedUserId = runCatching { preferences.getSavedUserId() }.getOrDefault("")

        val cookieMap = parseCookies(cookieHeader)

        val resolvedToken = savedToken.ifBlank {
            extractFirstMatching(
                cookieMap,
                listOf("token", "auth_token", "user_token", "linklive_token", "session_token", "PHPSESSID")
            )
        }

        val resolvedUserId = savedUserId.ifBlank {
            extractFirstMatching(
                cookieMap,
                listOf("usuario_id", "user_id", "id_usuario", "adulto_id", "uid", "id")
            )
        }

        return SessionCredentials(
            userId = resolvedUserId,
            token = resolvedToken,
            cookieHeader = cookieHeader
        )
    }

    private fun parseCookies(cookieHeader: String): Map<String, String> {
        if (cookieHeader.isBlank()) return emptyMap()
        return cookieHeader.split(";").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
        }.toMap()
    }

    private fun extractFirstMatching(
        cookies: Map<String, String>,
        keys: List<String>
    ): String {
        for (key in keys) {
            val value = cookies.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            if (!value.isNullOrBlank()) return value
        }
        return ""
    }

    private data class SessionCredentials(
        val userId: String,
        val token: String,
        val cookieHeader: String
    )
}
