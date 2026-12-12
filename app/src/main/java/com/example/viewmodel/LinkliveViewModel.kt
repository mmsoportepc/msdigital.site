package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LinklivePreferences
import com.example.permissions.LinklivePermissionStatus
import com.example.permissions.PermissionChecker
import com.example.service.LinkliveSessionService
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
    val isServiceRunning: Boolean = false,
    val isFallMonitoringActive: Boolean = false,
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
            isServiceRunning = LinkliveSessionService.isRunning.value,
            isFallMonitoringActive = LinkliveSessionService.isFallMonitoringActive.value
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
            combine(
                preferences.hasCompletedOnboarding,
                preferences.keepScreenOn,
                preferences.fallDetectionEnabled,
                LinkliveSessionService.isRunning,
                LinkliveSessionService.isFallMonitoringActive
            ) { onboardingDone, keepScreenOn, fallEnabled, serviceRunning, fallActive ->
                PreferenceSnapshot(
                    onboardingDone = onboardingDone,
                    keepScreenOn = keepScreenOn,
                    fallEnabled = fallEnabled,
                    serviceRunning = serviceRunning,
                    fallActive = fallActive
                )
            }.collect { snap ->
                _uiState.update { state ->
                    state.copy(
                        isPreferencesLoaded = true,
                        hasCompletedOnboarding = snap.onboardingDone,
                        keepScreenOn = snap.keepScreenOn,
                        fallDetectionEnabled = snap.fallEnabled,
                        isServiceRunning = snap.serviceRunning,
                        isFallMonitoringActive = snap.fallActive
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
        if (status.hasForegroundLocation || _uiState.value.fallDetectionEnabled) {
            LinkliveSessionService.start(context)
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            preferences.setOnboardingCompleted(true)
        }
        ensureSessionServiceRunning()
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
                ensureSessionServiceRunning()
            }
        }
    }

    fun saveAuthToken(token: String) {
        if (token.isBlank()) return
        viewModelScope.launch {
            preferences.saveAuthToken(token)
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

    fun ensureSessionServiceRunning() {
        val context = getApplication<Application>()
        LinkliveSessionService.start(context)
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
        val serviceRunning: Boolean,
        val fallActive: Boolean
    )
}
