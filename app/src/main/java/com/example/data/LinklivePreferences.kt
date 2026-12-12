package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.linkliveDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "linklive_preferences"
)

class LinklivePreferences(private val context: Context) {

    private object Keys {
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val FALL_DETECTION_ENABLED = booleanPreferencesKey("fall_detection_enabled")
        val AUTH_TOKEN = stringPreferencesKey("auth_token")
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

    suspend fun getSavedAuthToken(): String = authToken.first()

    suspend fun isFallDetectionEnabled(): Boolean = fallDetectionEnabled.first()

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
}
