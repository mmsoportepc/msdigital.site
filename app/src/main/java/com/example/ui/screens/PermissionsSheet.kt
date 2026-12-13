package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.FallTriggerLogEntry
import com.example.fall.FallDetectionState
import com.example.permissions.LinklivePermissionStatus
import com.example.ui.components.FallTriggerLogCard
import com.example.ui.components.PermissionStepCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsSheet(
    permissionStatus: LinklivePermissionStatus,
    isLocationServiceRunning: Boolean,
    lastLocationSyncMs: Long,
    pendingLocationCount: Int,
    isServiceRunning: Boolean,
    isFallMonitoringActive: Boolean,
    fallDetectionState: FallDetectionState,
    fallTriggerLogs: List<FallTriggerLogEntry>,
    fallDetectionEnabled: Boolean,
    keepScreenOn: Boolean,
    onRequestForegroundLocation: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    onRequestBodySensors: () -> Unit,
    onRequestNotifications: () -> Unit,
    onToggleFallDetection: (Boolean) -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onClearFallLogs: () -> Unit,
    onTriggerManualSos: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.sheet_permissions_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = stringResource(R.string.sheet_permissions_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Immediate manual SOS button for emergencies
            Button(
                onClick = onTriggerManualSos,
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 62.dp)
                    .testTag("sheet_sos_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.sheet_sos_button),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            // GPS Hardware off warning banner
            if (!permissionStatus.isLocationServiceEnabled) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GpsOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = stringResource(R.string.sheet_gps_disabled_banner),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Button(
                            onClick = onOpenLocationSettings,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("enable_gps_hardware_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_enable_gps),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // Native background location tracking status card
            val locationActive = isLocationServiceRunning && permissionStatus.hasForegroundLocation
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (locationActive) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                ),
                border = BorderStroke(
                    1.dp,
                    if (locationActive) {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.VerifiedUser,
                        contentDescription = null,
                        tint = if (locationActive) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(30.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.sheet_session_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(
                                if (locationActive) R.string.sheet_session_active
                                else R.string.sheet_session_inactive
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (lastLocationSyncMs > 0L) {
                            val formattedTime = android.text.format.DateFormat.format(
                                "HH:mm",
                                lastLocationSyncMs
                            ).toString()
                            Text(
                                text = stringResource(R.string.sheet_location_last_sync, formattedTime),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (pendingLocationCount > 0) {
                            Text(
                                text = stringResource(
                                    R.string.sheet_location_pending_queue,
                                    pendingLocationCount
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }

            // Fall detection toggle
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.sheet_fall_detection_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.sheet_fall_detection_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = fallDetectionEnabled,
                        onCheckedChange = onToggleFallDetection,
                        modifier = Modifier.testTag("fall_detection_switch")
                    )
                }
            }

            // In-app fall acceleration diagnostic log
            FallTriggerLogCard(
                detectionState = fallDetectionState,
                logs = fallTriggerLogs,
                onClearLogs = onClearFallLogs
            )

            // Permissions checklist
            PermissionStepCard(
                icon = Icons.Filled.LocationOn,
                title = stringResource(R.string.perm_location_title),
                description = stringResource(R.string.perm_location_desc),
                isGranted = permissionStatus.hasForegroundLocation,
                actionLabel = stringResource(R.string.perm_location_button),
                buttonTestTag = "sheet_perm_location_button",
                onActionClick = onRequestForegroundLocation
            )

            if (permissionStatus.requiresBackgroundPermission) {
                PermissionStepCard(
                    icon = Icons.Filled.MyLocation,
                    title = stringResource(R.string.perm_background_title),
                    description = stringResource(R.string.perm_background_desc),
                    hint = stringResource(R.string.perm_background_hint),
                    isGranted = permissionStatus.hasBackgroundLocation,
                    actionLabel = stringResource(R.string.perm_background_button),
                    buttonTestTag = "sheet_perm_background_button",
                    isEnabled = permissionStatus.hasForegroundLocation,
                    disabledMessage = stringResource(R.string.perm_status_requires_location),
                    onActionClick = onRequestBackgroundLocation
                )
            }

            PermissionStepCard(
                icon = Icons.Filled.MonitorHeart,
                title = stringResource(R.string.perm_sensors_title),
                description = stringResource(R.string.perm_sensors_desc),
                isGranted = permissionStatus.hasBodySensors,
                actionLabel = stringResource(R.string.perm_sensors_button),
                buttonTestTag = "sheet_perm_sensors_button",
                onActionClick = onRequestBodySensors
            )

            if (permissionStatus.requiresNotificationPermission) {
                PermissionStepCard(
                    icon = Icons.Filled.NotificationsActive,
                    title = stringResource(R.string.perm_notifications_title),
                    description = stringResource(R.string.perm_notifications_desc),
                    isGranted = permissionStatus.hasNotificationPermission,
                    actionLabel = stringResource(R.string.perm_notifications_button),
                    buttonTestTag = "sheet_perm_notifications_button",
                    onActionClick = onRequestNotifications
                )
            }

            PermissionStepCard(
                icon = Icons.Filled.BatteryChargingFull,
                title = stringResource(R.string.perm_battery_title),
                description = stringResource(R.string.perm_battery_desc),
                hint = stringResource(R.string.perm_battery_hint),
                isGranted = permissionStatus.isIgnoringBatteryOptimizations,
                actionLabel = stringResource(R.string.perm_battery_button),
                buttonTestTag = "battery_settings_button",
                onActionClick = onOpenBatterySettings
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Keep screen awake toggle
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.sheet_keep_screen_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.sheet_keep_screen_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = keepScreenOn,
                        onCheckedChange = onToggleKeepScreenOn,
                        modifier = Modifier.testTag("keep_screen_on_switch")
                    )
                }
            }

            OutlinedButton(
                onClick = onOpenAppSettings,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("app_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.action_open_settings),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Button(
                onClick = onDismiss,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag("close_permissions_sheet_button")
            ) {
                Text(
                    text = stringResource(R.string.action_close),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
