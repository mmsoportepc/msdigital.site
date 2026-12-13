package com.example.network

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import com.example.data.LinklivePreferences
import com.example.permissions.PermissionChecker
import com.example.service.LocationTrackingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

sealed interface FallAlertSendResult {
    data class Success(
        val httpCode: Int,
        val latitude: Double?,
        val longitude: Double?
    ) : FallAlertSendResult

    data class Failure(
        val reason: String
    ) : FallAlertSendResult
}

object FallAlertApiClient {

    private const val TAG = "FallAlertApiClient"
    const val FALL_ALERT_ENDPOINT = "https://msdigital.site/linklive/public/api/detectar_caida.php"
    private const val LINKLIVE_BASE_URL = "https://msdigital.site"
    private const val MAX_RETRY_ATTEMPTS = 3

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    suspend fun sendFallAlert(
        context: Context,
        message: String,
        isManualSos: Boolean
    ): FallAlertSendResult = withContext(Dispatchers.IO) {
        val preferences = LinklivePreferences(context)
        val savedToken = runCatching { preferences.getSavedAuthToken() }.getOrDefault("")
        val savedUserId = runCatching { preferences.getSavedUserId() }.getOrDefault("")

        val cookieHeader = runCatching {
            CookieManager.getInstance().getCookie(LINKLIVE_BASE_URL)
                ?: CookieManager.getInstance().getCookie(FALL_ALERT_ENDPOINT)
                ?: ""
        }.getOrDefault("")

        val resolvedToken = savedToken.ifBlank { extractTokenFromCookies(cookieHeader) }

        val location = resolveCurrentLocation(context)
        val lat = location?.latitude
        val lng = location?.longitude

        val payload = JSONObject().apply {
            put("token", resolvedToken)
            put("usuario_id", savedUserId)
            put("latitud", lat ?: JSONObject.NULL)
            put("longitud", lng ?: JSONObject.NULL)
            put("mensaje", message)
            put("origen", if (isManualSos) "sos_manual" else "automatico")
            put("timestamp", System.currentTimeMillis())
        }.toString()

        var lastError = "No se pudo conectar con el servidor de Linklive."

        for (attempt in 1..MAX_RETRY_ATTEMPTS) {
            try {
                val requestBuilder = Request.Builder()
                    .url(FALL_ALERT_ENDPOINT)
                    .post(payload.toRequestBody(jsonMediaType))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json; charset=utf-8")

                if (cookieHeader.isNotBlank()) {
                    requestBuilder.header("Cookie", cookieHeader)
                }
                if (resolvedToken.isNotBlank()) {
                    requestBuilder.header("Authorization", "Bearer $resolvedToken")
                }

                httpClient.newCall(requestBuilder.build()).execute().use { response ->
                    if (response.isSuccessful) {
                        return@withContext FallAlertSendResult.Success(
                            httpCode = response.code,
                            latitude = lat,
                            longitude = lng
                        )
                    } else {
                        lastError = "Respuesta del servidor (${response.code})."
                        Log.w(TAG, "Fall alert HTTP error ${response.code} on attempt $attempt")
                    }
                }
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: "Error de red al enviar alerta."
                Log.w(TAG, "Fall alert network failure on attempt $attempt", e)
            }

            if (attempt < MAX_RETRY_ATTEMPTS) {
                delay(1_200L * attempt)
            }
        }

        FallAlertSendResult.Failure(lastError)
    }

    private fun extractTokenFromCookies(cookieHeader: String): String {
        if (cookieHeader.isBlank()) return ""
        val pairs = cookieHeader.split(";").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
        }.toMap()

        val preferredKeys = listOf(
            "token",
            "auth_token",
            "user_token",
            "linklive_token",
            "session_token",
            "PHPSESSID"
        )
        for (key in preferredKeys) {
            val match = pairs.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            if (!match.isNullOrBlank()) return match
        }
        return ""
    }

    private suspend fun resolveCurrentLocation(context: Context): Location? {
        // 1. Check fresh location already captured by our dedicated location service (within 60s)
        val serviceLocation = LocationTrackingService.lastLocation.value
        val now = System.currentTimeMillis()
        if (serviceLocation != null && (now - serviceLocation.time) <= 60_000L) {
            return serviceLocation
        }

        if (!PermissionChecker.check(context).hasForegroundLocation) {
            return serviceLocation
        }

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return serviceLocation

        // 2. Try a quick live GPS fix (up to 3.5 seconds) so coordinates are fresh
        val freshLocation = withTimeoutOrNull(3_500L) {
            requestSingleLocationFix(context, manager)
        }
        if (freshLocation != null) {
            return freshLocation
        }

        // 3. Fallback to best last-known location across providers
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }

        var bestLastKnown: Location? = serviceLocation
        for (provider in providers) {
            val loc = try {
                if (LocationManagerCompat.hasProvider(manager, provider)) {
                    manager.getLastKnownLocation(provider)
                } else {
                    null
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "No location permission for provider $provider", e)
                null
            } catch (e: Exception) {
                null
            }

            if (loc != null && (bestLastKnown == null || loc.time > bestLastKnown.time)) {
                bestLastKnown = loc
            }
        }

        return bestLastKnown
    }

    private suspend fun requestSingleLocationFix(
        context: Context,
        manager: LocationManager
    ): Location? = suspendCancellableCoroutine { continuation ->
        val provider = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                LocationManagerCompat.hasProvider(manager, LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            LocationManagerCompat.hasProvider(manager, LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            LocationManagerCompat.hasProvider(manager, LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            else -> null
        }

        if (provider == null) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }

        val cancellationSignal = CancellationSignal()
        continuation.invokeOnCancellation { cancellationSignal.cancel() }

        try {
            LocationManagerCompat.getCurrentLocation(
                manager,
                provider,
                cancellationSignal,
                ContextCompat.getMainExecutor(context)
            ) { location ->
                if (continuation.isActive) {
                    continuation.resume(location)
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException requesting current location", e)
            if (continuation.isActive) continuation.resume(null)
        } catch (e: Exception) {
            Log.w(TAG, "Failed requesting current location", e)
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
