package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.permissions.LinklivePermissionStatus
import com.example.ui.components.PermissionStepCard

@Composable
fun OnboardingScreen(
    permissionStatus: LinklivePermissionStatus,
    onRequestForegroundLocation: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    onRequestBodySensors: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onEnterLinklive: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp,
                tonalElevation = 2.dp
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onEnterLinklive,
                            shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (permissionStatus.hasForegroundLocation) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp)
                                .testTag("enter_linklive_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_enter_linklive),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.size(10.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        if (!permissionStatus.allRecommendedGranted) {
                            TextButton(
                                onClick = onEnterLinklive,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("skip_onboarding_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.action_continue_anyway),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_linklive_welcome_1797028166062),
                        contentDescription = stringResource(R.string.cd_welcome_illustration),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(176.dp)
                            .clip(MaterialTheme.shapes.extraLarge)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.welcome_badge),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.welcome_title),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )

                    Text(
                        text = stringResource(R.string.welcome_subtitle),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Step 1: Foreground Location
                PermissionStepCard(
                    icon = Icons.Filled.LocationOn,
                    title = stringResource(R.string.perm_location_title),
                    description = stringResource(R.string.perm_location_desc),
                    isGranted = permissionStatus.hasForegroundLocation,
                    actionLabel = stringResource(R.string.perm_location_button),
                    buttonTestTag = "perm_location_button",
                    onActionClick = onRequestForegroundLocation
                )

                // Step 2: Background Location (Android 10+)
                if (permissionStatus.requiresBackgroundPermission) {
                    PermissionStepCard(
                        icon = Icons.Filled.MyLocation,
                        title = stringResource(R.string.perm_background_title),
                        description = stringResource(R.string.perm_background_desc),
                        hint = stringResource(R.string.perm_background_hint),
                        isGranted = permissionStatus.hasBackgroundLocation,
                        actionLabel = stringResource(R.string.perm_background_button),
                        buttonTestTag = "perm_background_button",
                        isEnabled = permissionStatus.hasForegroundLocation,
                        disabledMessage = stringResource(R.string.perm_status_requires_location),
                        onActionClick = onRequestBackgroundLocation
                    )
                }

                // Step 3: Body / Motion Sensors
                PermissionStepCard(
                    icon = Icons.Filled.MonitorHeart,
                    title = stringResource(R.string.perm_sensors_title),
                    description = stringResource(R.string.perm_sensors_desc),
                    isGranted = permissionStatus.hasBodySensors,
                    actionLabel = stringResource(R.string.perm_sensors_button),
                    buttonTestTag = "perm_sensors_button",
                    onActionClick = onRequestBodySensors
                )

                // Step 4: Persistent Notification & Fall Alerts (Android 13+)
                if (permissionStatus.requiresNotificationPermission) {
                    PermissionStepCard(
                        icon = Icons.Filled.NotificationsActive,
                        title = stringResource(R.string.perm_notifications_title),
                        description = stringResource(R.string.perm_notifications_desc),
                        isGranted = permissionStatus.hasNotificationPermission,
                        actionLabel = stringResource(R.string.perm_notifications_button),
                        buttonTestTag = "perm_notifications_button",
                        onActionClick = onRequestNotifications
                    )
                }

                // Step 5: Unrestricted Battery Usage
                PermissionStepCard(
                    icon = Icons.Filled.BatteryChargingFull,
                    title = stringResource(R.string.perm_battery_title),
                    description = stringResource(R.string.perm_battery_desc),
                    hint = stringResource(R.string.perm_battery_hint),
                    isGranted = permissionStatus.isIgnoringBatteryOptimizations,
                    actionLabel = stringResource(R.string.perm_battery_button),
                    buttonTestTag = "perm_battery_button",
                    onActionClick = onOpenBatterySettings
                )

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}
