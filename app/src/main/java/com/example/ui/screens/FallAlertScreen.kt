package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R

sealed interface FallAlertUiState {
    data class Countdown(
        val secondsRemaining: Int,
        val totalSeconds: Int = 15
    ) : FallAlertUiState

    data object Sending : FallAlertUiState

    data class Sent(
        val latitude: Double?,
        val longitude: Double?
    ) : FallAlertUiState

    data class Failed(
        val reason: String
    ) : FallAlertUiState
}

@Composable
fun FallAlertScreen(
    uiState: FallAlertUiState,
    onConfirmImOk: () -> Unit,
    onTriggerSosNow: () -> Unit,
    onRetrySend: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Prevent accidental back swipe during active emergency countdown
    BackHandler(enabled = uiState is FallAlertUiState.Countdown || uiState is FallAlertUiState.Sending) {
        // User must explicitly tap "SÍ, ESTOY BIEN" to cancel an active fall countdown
    }

    val backgroundBrush = when (uiState) {
        is FallAlertUiState.Countdown,
        is FallAlertUiState.Sending,
        is FallAlertUiState.Failed -> Brush.verticalGradient(
            colors = listOf(
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
                MaterialTheme.colorScheme.background
            )
        )
        is FallAlertUiState.Sent -> Brush.verticalGradient(
            colors = listOf(
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                MaterialTheme.colorScheme.background
            )
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundBrush)
                .padding(innerPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 540.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                when (uiState) {
                    is FallAlertUiState.Countdown -> {
                        CountdownContent(
                            secondsRemaining = uiState.secondsRemaining,
                            totalSeconds = uiState.totalSeconds,
                            onConfirmImOk = onConfirmImOk,
                            onTriggerSosNow = onTriggerSosNow
                        )
                    }

                    FallAlertUiState.Sending -> {
                        SendingContent()
                    }

                    is FallAlertUiState.Sent -> {
                        SentContent(
                            latitude = uiState.latitude,
                            longitude = uiState.longitude,
                            onFinish = onFinish
                        )
                    }

                    is FallAlertUiState.Failed -> {
                        FailedContent(
                            reason = uiState.reason,
                            onRetrySend = onRetrySend,
                            onCancel = onFinish
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CountdownContent(
    secondsRemaining: Int,
    totalSeconds: Int,
    onConfirmImOk: () -> Unit,
    onTriggerSosNow: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.error
    ) {
        Text(
            text = stringResource(R.string.fall_alert_badge),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onError,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
        )
    }

    Text(
        text = stringResource(R.string.fall_alert_question),
        style = MaterialTheme.typography.headlineLarge.copy(
            fontSize = 38.sp,
            lineHeight = 46.sp
        ),
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )

    // Large high-contrast animated countdown ring
    val targetFraction = (secondsRemaining.toFloat() / totalSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)
    val animatedSweep by animateFloatAsState(
        targetValue = targetFraction * 360f,
        animationSpec = tween(durationMillis = 450),
        label = "fall_countdown_sweep"
    )
    val ringColor = MaterialTheme.colorScheme.error
    val trackColor = MaterialTheme.colorScheme.errorContainer

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(188.dp)
            .testTag("fall_countdown_timer")
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = 14.dp.toPx()
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth)
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = animatedSweep,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = secondsRemaining.toString(),
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 62.sp,
                    lineHeight = 66.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.error
            )
            Text(
                text = "seg",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Text(
        text = stringResource(R.string.fall_alert_countdown_desc, secondsRemaining),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Spacer(modifier = Modifier.height(6.dp))

    // Giant unmistakable cancel button ("SÍ, ESTOY BIEN")
    Button(
        onClick = onConfirmImOk,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.secondary,
            contentColor = MaterialTheme.colorScheme.onSecondary
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 78.dp)
            .testTag("fall_alert_im_ok_button")
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(30.dp)
        )
        Spacer(modifier = Modifier.size(12.dp))
        Text(
            text = stringResource(R.string.fall_alert_im_ok_button),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        )
    }

    // Immediate SOS button
    Button(
        onClick = onTriggerSosNow,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .testTag("fall_alert_sos_button")
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            modifier = Modifier.size(26.dp)
        )
        Spacer(modifier = Modifier.size(10.dp))
        Text(
            text = stringResource(R.string.fall_alert_sos_button),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
private fun SendingContent() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.size(96.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.error,
                strokeWidth = 6.dp,
                modifier = Modifier.size(56.dp)
            )
        }
    }

    Text(
        text = stringResource(R.string.fall_alert_sending_title),
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )

    Text(
        text = stringResource(R.string.fall_alert_sending_desc),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun SentContent(
    latitude: Double?,
    longitude: Double?,
    onFinish: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(96.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondary,
                modifier = Modifier.size(50.dp)
            )
        }
    }

    Text(
        text = stringResource(R.string.fall_alert_sent_title),
        style = MaterialTheme.typography.headlineLarge,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )

    Text(
        text = stringResource(R.string.fall_alert_sent_desc),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    if (latitude != null && longitude != null) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Text(
                text = "GPS: %.5f, %.5f".format(latitude, longitude),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    Button(
        onClick = onFinish,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .testTag("fall_alert_done_button")
    ) {
        Text(
            text = stringResource(R.string.fall_alert_done_button),
            style = MaterialTheme.typography.titleMedium
        )
    }
}

@Composable
private fun FailedContent(
    reason: String,
    onRetrySend: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.size(92.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
        }
    }

    Text(
        text = stringResource(R.string.fall_alert_error_title),
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center
    )

    Text(
        text = stringResource(R.string.fall_alert_error_desc),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    if (reason.isNotBlank()) {
        Text(
            text = reason,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center
        )
    }

    Button(
        onClick = onRetrySend,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 66.dp)
            .testTag("fall_alert_retry_button")
    ) {
        Icon(
            imageVector = Icons.Filled.Refresh,
            contentDescription = null,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.size(10.dp))
        Text(
            text = stringResource(R.string.fall_alert_retry_sos),
            style = MaterialTheme.typography.titleMedium
        )
    }

    OutlinedButton(
        onClick = onCancel,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag("fall_alert_close_error_button")
    ) {
        Text(
            text = stringResource(R.string.fall_alert_done_button),
            style = MaterialTheme.typography.labelLarge
        )
    }
}
