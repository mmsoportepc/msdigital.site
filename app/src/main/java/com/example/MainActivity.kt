package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.permissions.PermissionChecker
import com.example.ui.components.BackgroundLocationDisclosureDialog
import com.example.ui.screens.LinkliveWebScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.PermissionsSheet
import com.example.ui.theme.LinkliveTheme
import com.example.viewmodel.LinkliveViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            LinkliveTheme {
                LinkliveApp(
                    onKeepScreenOnChanged = { enabled ->
                        if (enabled) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun LinkliveApp(
    onKeepScreenOnChanged: (Boolean) -> Unit,
    viewModel: LinkliveViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(uiState.keepScreenOn) {
        onKeepScreenOnChanged(uiState.keepScreenOn)
    }

    // Refresh permission states and keep foreground safety service alive whenever returning to the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val foregroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result.values.any { it }
        viewModel.refreshPermissions()
        if (granted) {
            // Android 10/11+ two-step flow: once foreground location is granted, prompt step 2
            val updatedStatus = PermissionChecker.check(context)
            if (updatedStatus.requiresBackgroundPermission && !updatedStatus.hasBackgroundLocation) {
                viewModel.showBackgroundDisclosure()
            }
        } else {
            val activity = context as? ComponentActivity
            val canAskAgain = activity != null && (
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) || ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            if (!canAskAgain) {
                PermissionChecker.openAppSettings(context)
            }
        }
    }

    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activity = context as? ComponentActivity
            val canAskAgain = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION
                )
            if (!canAskAgain) {
                PermissionChecker.openAppSettings(context)
            }
        }
    }

    val bodySensorsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted) {
            val activity = context as? ComponentActivity
            val canAskAgain = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.BODY_SENSORS
                )
            if (!canAskAgain) {
                PermissionChecker.openAppSettings(context)
            }
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context as? ComponentActivity
            val canAskAgain = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            if (!canAskAgain) {
                PermissionChecker.openAppSettings(context)
            }
        }
    }

    val requestForegroundLocation = {
        foregroundLocationLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    val requestBackgroundLocationWithDisclosure = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewModel.showBackgroundDisclosure()
        } else {
            requestForegroundLocation()
        }
    }

    val requestBodySensors = {
        bodySensorsLauncher.launch(Manifest.permission.BODY_SENSORS)
    }

    val requestNotifications = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val openBatterySettings = {
        PermissionChecker.openBatteryOptimizationSettings(context)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        when {
            !uiState.isPreferencesLoaded -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }

            uiState.shouldShowOnboarding -> {
                OnboardingScreen(
                    permissionStatus = uiState.permissionStatus,
                    onRequestForegroundLocation = requestForegroundLocation,
                    onRequestBackgroundLocation = requestBackgroundLocationWithDisclosure,
                    onRequestBodySensors = requestBodySensors,
                    onRequestNotifications = requestNotifications,
                    onOpenBatterySettings = openBatterySettings,
                    onEnterLinklive = { viewModel.completeOnboarding() }
                )
            }

            else -> {
                LinkliveWebScreen(
                    permissionStatus = uiState.permissionStatus,
                    isOnline = uiState.isOnline,
                    loadState = uiState.webViewLoadState,
                    reloadTrigger = uiState.reloadTrigger,
                    onProgressChanged = viewModel::onWebViewProgressChanged,
                    onPageFinished = viewModel::onWebViewPageFinished,
                    onPageError = viewModel::onWebViewError,
                    onRequestReload = viewModel::triggerReload,
                    onOpenPermissions = viewModel::openPermissionsSheet,
                    onRequestLocationPermissionFromWeb = requestForegroundLocation,
                    onSessionCaptured = viewModel::saveSessionIdentity
                )
            }
        }

        if (uiState.showPermissionsSheet) {
            PermissionsSheet(
                permissionStatus = uiState.permissionStatus,
                isLocationServiceRunning = uiState.isLocationServiceRunning,
                lastLocationSyncMs = uiState.lastLocationSyncMs,
                pendingLocationCount = uiState.pendingLocationCount,
                isServiceRunning = uiState.isServiceRunning,
                isFallMonitoringActive = uiState.isFallMonitoringActive,
                fallDetectionState = uiState.fallDetectionState,
                fallTriggerLogs = uiState.fallTriggerLogs,
                fallDetectionEnabled = uiState.fallDetectionEnabled,
                keepScreenOn = uiState.keepScreenOn,
                onRequestForegroundLocation = requestForegroundLocation,
                onRequestBackgroundLocation = requestBackgroundLocationWithDisclosure,
                onRequestBodySensors = requestBodySensors,
                onRequestNotifications = requestNotifications,
                onToggleFallDetection = viewModel::setFallDetectionEnabled,
                onToggleKeepScreenOn = viewModel::setKeepScreenOn,
                onClearFallLogs = viewModel::clearFallTriggerLogs,
                onTriggerManualSos = {
                    viewModel.closePermissionsSheet()
                    context.startActivity(
                        FallAlertActivity.createIntent(
                            context = context,
                            startImmediateSos = true
                        )
                    )
                },
                onOpenLocationSettings = { PermissionChecker.openLocationSettings(context) },
                onOpenBatterySettings = openBatterySettings,
                onOpenAppSettings = { PermissionChecker.openAppSettings(context) },
                onDismiss = viewModel::closePermissionsSheet
            )
        }

        if (uiState.showBackgroundDisclosure) {
            BackgroundLocationDisclosureDialog(
                onConfirm = {
                    viewModel.dismissBackgroundDisclosure()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }
                },
                onDismiss = viewModel::dismissBackgroundDisclosure
            )
        }
    }
}
