package com.example.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

data class LinklivePermissionStatus(
    val hasFineLocation: Boolean = false,
    val hasCoarseLocation: Boolean = false,
    val hasBackgroundLocation: Boolean = false,
    val hasBodySensors: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val isLocationServiceEnabled: Boolean = true,
    val isIgnoringBatteryOptimizations: Boolean = false
) {
    val hasForegroundLocation: Boolean
        get() = hasFineLocation || hasCoarseLocation

    val requiresBackgroundPermission: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    val requiresNotificationPermission: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    val isFullGpsReady: Boolean
        get() = hasForegroundLocation && hasBackgroundLocation && isLocationServiceEnabled

    val allRecommendedGranted: Boolean
        get() = hasForegroundLocation &&
            hasBackgroundLocation &&
            hasBodySensors &&
            hasNotificationPermission &&
            isIgnoringBatteryOptimizations
}

object PermissionChecker {

    fun check(context: Context): LinklivePermissionStatus {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val hasForeground = fine || coarse

        val background = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            hasForeground
        }

        val bodySensors = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BODY_SENSORS
        ) == PackageManager.PERMISSION_GRANTED

        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val isLocationEnabled = locationManager?.let {
            LocationManagerCompat.isLocationEnabled(it)
        } ?: true

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBatteryOptimizations = powerManager?.isIgnoringBatteryOptimizations(
            context.packageName
        ) ?: false

        return LinklivePermissionStatus(
            hasFineLocation = fine,
            hasCoarseLocation = coarse,
            hasBackgroundLocation = background,
            hasBodySensors = bodySensors,
            hasNotificationPermission = notifications,
            isLocationServiceEnabled = isLocationEnabled,
            isIgnoringBatteryOptimizations = ignoringBatteryOptimizations
        )
    }

    fun openAppSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openLocationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            openAppSettings(context)
        }
    }
}
