package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.FallTriggerLogEntry
import com.example.data.LinklivePreferences
import com.example.fall.FallDetectionState
import com.example.permissions.LinklivePermissionStatus
import com.example.permissions.PermissionChecker
import com.example.service.LinkliveSessionService
import com.example.service.LocationTrackingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface WebViewLoadState {
    data class Loading(val progress: Int = 10) : WebViewLoadState
    data object Loaded : WebViewLoadState
    data class Error(val isOffline: Boolean) : WebViewLoadState
}

data class LinkliveUiState(
    val isPreferencesLoaded: Boolean = false,
    val hasCompletedOnboarding: Boolean = false,
    val keepScreenOn: Boolean = false,
    val fallDetectionEnabled: Boolean = true,
    val permissionStatus: LinklivePermissionStatus = LinklivePermissionStatus(),
    val isOnline: Boolean = true,
    val isLocationServiceRunning: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isFallMonitoringActive: Boolean = false,
    val fallDetectionState: FallDetectionState = FallDetectionState.MONITORING,
    val fallTriggerLogs: List<FallTriggerLogEntry> = emptyList(),
    val lastLocationSyncMs: Long = 0L,
    val pendingLocationCount: Int = 0,
    val showPermissionsSheet: Boolean = false,
    val showBackgroundDisclosure: Boolean = false,
    val webViewLoadState: WebViewLoadState = WebViewLoadState.Loading(10),
    val reloadTrigger: Int = 0
) {
    val shouldShowOnboarding: Boolean
        get() = isPreferencesLoaded && !hasCompletedOnboarding && !permissionStatus.allRecommendedGranted
}

class LinkliveViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = LinklivePreferences(application)
    private val connectivityManager =
        application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _uiState = MutableStateFlow(
        LinkliveUiState(
            permissionStatus = PermissionChecker.check(application),
            isOnline = checkInitialOnlineState(),
            isLocationServiceRunning = LocationTrackingService.isRunning.value,
            isServiceRunning = LinkliveSessionService.isRunning.value,
            isFallMonitoringActive = LinkliveSessionService.isFallMonitoringActive.value,
            fallDetectionState = LinkliveSessionService.detectionState.value,
            lastLocationSyncMs = LocationTrackingService.lastSyncTimestampMs.value,
            pendingLocationCount = LocationTrackingService.pendingQueueSize.value
        )
    )
    val uiState: StateFlow<LinkliveUiState> = _uiState.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasInOfflineError =
                (_uiState.value.webViewLoadState as? WebViewLoadState.Error)?.isOffline == true
            _uiState.update { state ->
                state.copy(
                    isOnline = true,
                    reloadTrigger = if (wasInOfflineError) state.reloadTrigger + 1 else state.reloadTrigger
                )
            }
        }

        override fun onLost(network: Network) {
            _uiState.update { it.copy(isOnline = checkInitialOnlineState()) }
        }
    }

    init {
        viewModelScope.launch {
            val prefFlow = combine(
                preferences.hasCompletedOnboarding,
                preferences.keepScreenOn,
                preferences.fallDetectionEnabled,
                preferences.fallTriggerLogs
            ) { onboardingDone, keepScreenOn, fallEnabled, fallLogs ->
                PreferenceSnapshot(
                    onboardingDone = onboardingDone,
                    keepScreenOn = keepScreenOn,
                    fallEnabled = fallEnabled,
                    fallLogs = fallLogs
                )
            }

            val serviceFlow = combine(
                LocationTrackingService.isRunning,
                LocationTrackingService.lastSyncTimestampMs,
                LocationTrackingService.pendingQueueSize,
                LinkliveSessionService.isRunning,
                LinkliveSessionService.isFallMonitoringActive
            ) { locRunning, lastSync, pendingCount, fallServiceRunning, fallActive ->
                ServiceSnapshot(
                    locationServiceRunning = locRunning,
                    lastSyncMs = lastSync,
                    pendingCount = pendingCount,
                    fallServiceRunning = fallServiceRunning,
                    fallActive = fallActive
                )
            }

            combine(
                prefFlow,
                serviceFlow,
                LinkliveSessionService.detectionState
            ) { prefs, services, detectionState ->
                Triple(prefs, services, detectionState)
            }.collect { (prefs, services, detectionState) ->
                _uiState.update { state ->
                    state.copy(
                        isPreferencesLoaded = true,
                        hasCompletedOnboarding = prefs.onboardingDone,
                        keepScreenOn = prefs.keepScreenOn,
                        fallDetectionEnabled = prefs.fallEnabled,
                        fallTriggerLogs = prefs.fallLogs,
                        isLocationServiceRunning = services.locationServiceRunning,
                        lastLocationSyncMs = services.lastSyncMs,
                        pendingLocationCount = services.pendingCount,
                        isServiceRunning = services.fallServiceRunning,
                        isFallMonitoringActive = services.fallActive,
                        fallDetectionState = detectionState
                    )
                }
            }
        }

        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    private fun checkInitialOnlineState(): Boolean {
        val manager = connectivityManager ?: return true
        val activeNetwork = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun refreshPermissions() {
        val context = getApplication<Application>()
        val status = PermissionChecker.check(context)
        val online = checkInitialOnlineState()
        _uiState.update { state ->
            state.copy(
                permissionStatus = status,
                isOnline = online
            )
        }
        startSafetyServices(syncLocationNow = false)
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            preferences.setOnboardingCompleted(true)
        }
        startSafetyServices(syncLocationNow = true)
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setKeepScreenOn(enabled)
        }
    }

    fun setFallDetectionEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setFallDetectionEnabled(enabled)
            if (enabled) {
                LinkliveSessionService.start(getApplication())
            }
        }
    }

    fun clearFallTriggerLogs() {
        viewModelScope.launch {
            preferences.clearFallTriggerLogs()
        }
    }

    fun saveSessionIdentity(userId: String?, token: String?) {
        val cleanUserId = userId?.trim().orEmpty()
        val cleanToken = token?.trim().orEmpty()
        if (cleanUserId.isBlank() && cleanToken.isBlank()) return

        viewModelScope.launch {
            val previousUserId = preferences.getSavedUserId()
            if (cleanUserId.isNotBlank()) {
                preferences.saveUserId(cleanUserId)
            }
            if (cleanToken.isNotBlank()) {
                preferences.saveAuthToken(cleanToken)
            }
            // Trigger immediate native location sync once usuario_id becomes known
            if (cleanUserId.isNotBlank() && previousUserId != cleanUserId) {
                LocationTrackingService.start(getApplication(), syncNow = true)
            }
        }
    }

    fun openPermissionsSheet() {
        refreshPermissions()
        _uiState.update { it.copy(showPermissionsSheet = true) }
    }

    fun closePermissionsSheet() {
        _uiState.update { it.copy(showPermissionsSheet = false) }
    }

    fun showBackgroundDisclosure() {
        _uiState.update { it.copy(showBackgroundDisclosure = true) }
    }

    fun dismissBackgroundDisclosure() {
        _uiState.update { it.copy(showBackgroundDisclosure = false) }
    }

    fun onWebViewProgressChanged(progress: Int) {
        _uiState.update { state ->
            if (state.webViewLoadState is WebViewLoadState.Error && progress < 100) {
                state
            } else if (progress >= 100) {
                state.copy(webViewLoadState = WebViewLoadState.Loaded)
            } else {
                state.copy(webViewLoadState = WebViewLoadState.Loading(progress))
            }
        }
    }

    fun onWebViewPageFinished() {
        _uiState.update { state ->
            if (state.webViewLoadState is WebViewLoadState.Error) {
                state
            } else {
                state.copy(webViewLoadState = WebViewLoadState.Loaded)
            }
        }
    }

    fun onWebViewError() {
        val online = checkInitialOnlineState()
        _uiState.update { state ->
            state.copy(
                isOnline = online,
                webViewLoadState = WebViewLoadState.Error(isOffline = !online)
            )
        }
    }

    fun triggerReload() {
        _uiState.update { state ->
            state.copy(
                isOnline = checkInitialOnlineState(),
                webViewLoadState = WebViewLoadState.Loading(10),
                reloadTrigger = state.reloadTrigger + 1
            )
        }
    }

    fun startSafetyServices(syncLocationNow: Boolean = false) {
        val context = getApplication<Application>()
        if (PermissionChecker.check(context).hasForegroundLocation) {
            LocationTrackingService.start(context, syncNow = syncLocationNow)
        }
        if (_uiState.value.fallDetectionEnabled) {
            LinkliveSessionService.start(context)
        }
    }

    override fun onCleared() {
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
        super.onCleared()
    }

    private data class PreferenceSnapshot(
        val onboardingDone: Boolean,
        val keepScreenOn: Boolean,
        val fallEnabled: Boolean,
        val fallLogs: List<FallTriggerLogEntry>
    )

    private data class ServiceSnapshot(
        val locationServiceRunning: Boolean,
        val lastSyncMs: Long,
        val pendingCount: Int,
        val fallServiceRunning: Boolean,
        val fallActive: Boolean
    )
}
