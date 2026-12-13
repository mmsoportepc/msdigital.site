package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.linkliveDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "linklive_preferences"
)

data class PendingLocationEntry(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampMs: Long
)

data class FallTriggerLogEntry(
    val timestampMs: Long,
    val minFreeFallG: Float,
    val freeFallDurationMs: Long,
    val peakImpactG: Float,
    val stillnessAvgG: Float,
    val stillnessMaxDeviationG: Float
)

class LinklivePreferences(private val context: Context) {

    private object Keys {
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val FALL_DETECTION_ENABLED = booleanPreferencesKey("fall_detection_enabled")
        val AUTH_TOKEN = stringPreferencesKey("auth_token")
        val USER_ID = stringPreferencesKey("usuario_id")
        val PENDING_LOCATIONS_JSON = stringPreferencesKey("pending_locations_json")
        val LAST_LOCATION_SYNC_MS = longPreferencesKey("last_location_sync_ms")
        val FALL_TRIGGER_LOGS_JSON = stringPreferencesKey("fall_trigger_logs_json")
    }

    val hasCompletedOnboarding: Flow<Boolean> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.HAS_COMPLETED_ONBOARDING] ?: false
    }

    val keepScreenOn: Flow<Boolean> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.KEEP_SCREEN_ON] ?: false
    }

    val fallDetectionEnabled: Flow<Boolean> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.FALL_DETECTION_ENABLED] ?: true
    }

    val authToken: Flow<String> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.AUTH_TOKEN] ?: ""
    }

    val userId: Flow<String> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.USER_ID] ?: ""
    }

    val lastLocationSyncMs: Flow<Long> = context.linkliveDataStore.data.map { prefs ->
        prefs[Keys.LAST_LOCATION_SYNC_MS] ?: 0L
    }

    val fallTriggerLogs: Flow<List<FallTriggerLogEntry>> = context.linkliveDataStore.data.map { prefs ->
        parseFallTriggerLogs(prefs[Keys.FALL_TRIGGER_LOGS_JSON] ?: "")
    }

    suspend fun getSavedAuthToken(): String = authToken.first()

    suspend fun getSavedUserId(): String = userId.first()

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.HAS_COMPLETED_ONBOARDING] = completed
        }
    }

    suspend fun setKeepScreenOn(enabled: Boolean) {
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.KEEP_SCREEN_ON] = enabled
        }
    }

    suspend fun setFallDetectionEnabled(enabled: Boolean) {
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.FALL_DETECTION_ENABLED] = enabled
        }
    }

    suspend fun saveAuthToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isBlank()) return
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.AUTH_TOKEN] = trimmed
        }
    }

    suspend fun saveUserId(userId: String) {
        val trimmed = userId.trim()
        if (trimmed.isBlank()) return
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.USER_ID] = trimmed
        }
    }

    suspend fun setLastLocationSyncMs(timestampMs: Long) {
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.LAST_LOCATION_SYNC_MS] = timestampMs
        }
    }

    suspend fun addFallTriggerLog(entry: FallTriggerLogEntry) {
        context.linkliveDataStore.edit { prefs ->
            val current = parseFallTriggerLogs(prefs[Keys.FALL_TRIGGER_LOGS_JSON] ?: "").toMutableList()
            current.add(0, entry)
            val trimmed = current.take(MAX_FALL_TRIGGER_LOGS)
            prefs[Keys.FALL_TRIGGER_LOGS_JSON] = serializeFallTriggerLogs(trimmed)
        }
    }

    suspend fun clearFallTriggerLogs() {
        context.linkliveDataStore.edit { prefs ->
            prefs.remove(Keys.FALL_TRIGGER_LOGS_JSON)
        }
    }

    suspend fun getPendingLocations(): List<PendingLocationEntry> {
        val raw = context.linkliveDataStore.data.map { it[Keys.PENDING_LOCATIONS_JSON] ?: "" }.first()
        if (raw.isBlank()) return emptyList()
        return parsePendingLocations(raw)
    }

    suspend fun enqueuePendingLocation(entry: PendingLocationEntry): Int {
        var count = 0
        context.linkliveDataStore.edit { prefs ->
            val list = parsePendingLocations(prefs[Keys.PENDING_LOCATIONS_JSON] ?: "").toMutableList()
            // Avoid duplicate timestamps
            if (list.none { it.timestampMs == entry.timestampMs }) {
                list.add(entry)
            }
            while (list.size > MAX_PENDING_LOCATIONS) {
                list.removeAt(0)
            }
            count = list.size
            prefs[Keys.PENDING_LOCATIONS_JSON] = serializePendingLocations(list)
        }
        return count
    }

    suspend fun replacePendingLocations(entries: List<PendingLocationEntry>): Int {
        val trimmed = if (entries.size > MAX_PENDING_LOCATIONS) {
            entries.takeLast(MAX_PENDING_LOCATIONS)
        } else {
            entries
        }
        context.linkliveDataStore.edit { prefs ->
            prefs[Keys.PENDING_LOCATIONS_JSON] = serializePendingLocations(trimmed)
        }
        return trimmed.size
    }

    private fun parsePendingLocations(raw: String): List<PendingLocationEntry> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(
                        PendingLocationEntry(
                            latitude = obj.optDouble("lat"),
                            longitude = obj.optDouble("lng"),
                            accuracyMeters = obj.optDouble("acc", 0.0).toFloat(),
                            timestampMs = obj.optLong("ts")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializePendingLocations(entries: List<PendingLocationEntry>): String {
        val array = JSONArray()
        for (item in entries) {
            array.put(
                JSONObject().apply {
                    put("lat", item.latitude)
                    put("lng", item.longitude)
                    put("acc", item.accuracyMeters.toDouble())
                    put("ts", item.timestampMs)
                }
            )
        }
        return array.toString()
    }

    private fun parseFallTriggerLogs(raw: String): List<FallTriggerLogEntry> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    add(
                        FallTriggerLogEntry(
                            timestampMs = obj.optLong("ts"),
                            minFreeFallG = obj.optDouble("ffG", 0.0).toFloat(),
                            freeFallDurationMs = obj.optLong("ffMs"),
                            peakImpactG = obj.optDouble("impG", 0.0).toFloat(),
                            stillnessAvgG = obj.optDouble("stillG", 1.0).toFloat(),
                            stillnessMaxDeviationG = obj.optDouble("stillDevG", 0.0).toFloat()
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun serializeFallTriggerLogs(entries: List<FallTriggerLogEntry>): String {
        val array = JSONArray()
        for (item in entries) {
            array.put(
                JSONObject().apply {
                    put("ts", item.timestampMs)
                    put("ffG", item.minFreeFallG.toDouble())
                    put("ffMs", item.freeFallDurationMs)
                    put("impG", item.peakImpactG.toDouble())
                    put("stillG", item.stillnessAvgG.toDouble())
                    put("stillDevG", item.stillnessMaxDeviationG.toDouble())
                }
            )
        }
        return array.toString()
    }

    companion object {
        private const val MAX_PENDING_LOCATIONS = 50
        private const val MAX_FALL_TRIGGER_LOGS = 15
    }
}
