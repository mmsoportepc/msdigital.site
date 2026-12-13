package com.example

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.example.network.FallAlertApiClient
import com.example.network.FallAlertSendResult
import com.example.service.LinkliveSessionService
import com.example.ui.screens.FallAlertScreen
import com.example.ui.screens.FallAlertUiState
import com.example.ui.theme.LinkliveTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen emergency confirmation Activity displayed over the lock screen when
 * a possible fall is detected (15-second countdown) or when manual SOS is triggered.
 */
class FallAlertActivity : ComponentActivity() {

    private var alertUiState by mutableStateOf<FallAlertUiState>(
        FallAlertUiState.Countdown(secondsRemaining = COUNTDOWN_SECONDS, totalSeconds = COUNTDOWN_SECONDS)
    )
    private var lastWasManualSos: Boolean = false
    private var toneGenerator: ToneGenerator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureLockScreenAndWake()

        val immediateSos = intent?.getBooleanExtra(EXTRA_IMMEDIATE_SOS, false) == true
        lastWasManualSos = immediateSos

        if (immediateSos) {
            alertUiState = FallAlertUiState.Sending
        }

        toneGenerator = runCatching {
            ToneGenerator(AudioManager.STREAM_ALARM, 85)
        }.getOrNull()

        setContent {
            val coroutineScope = rememberCoroutineScope()

            // Drive 15-second countdown with tactile/audio pulse per second
            LaunchedEffect(alertUiState) {
                when (val current = alertUiState) {
                    is FallAlertUiState.Countdown -> {
                        triggerAlertPulse()
                        delay(1_000L)
                        if (alertUiState is FallAlertUiState.Countdown) {
                            val next = current.secondsRemaining - 1
                            if (next <= 0) {
                                lastWasManualSos = false
                                alertUiState = FallAlertUiState.Sending
                            } else {
                                alertUiState = current.copy(secondsRemaining = next)
                            }
                        }
                    }

                    FallAlertUiState.Sending -> {
                        stopVibration()
                        LinkliveSessionService.dismissFallAlertNotification(this@FallAlertActivity)
                        val message = if (lastWasManualSos) {
                            getString(R.string.fall_alert_default_message_sos)
                        } else {
                            getString(R.string.fall_alert_default_message_auto)
                        }
                        val result = FallAlertApiClient.sendFallAlert(
                            context = applicationContext,
                            message = message,
                            isManualSos = lastWasManualSos
                        )
                        LinkliveSessionService.notifyAlertResolved(this@FallAlertActivity)
                        alertUiState = when (result) {
                            is FallAlertSendResult.Success -> FallAlertUiState.Sent(
                                latitude = result.latitude,
                                longitude = result.longitude
                            )
                            is FallAlertSendResult.Failure -> FallAlertUiState.Failed(
                                reason = result.reason
                            )
                        }
                    }

                    else -> Unit
                }
            }

            LinkliveTheme {
                FallAlertScreen(
                    uiState = alertUiState,
                    onConfirmImOk = {
                        stopVibration()
                        LinkliveSessionService.notifyAlertResolved(this)
                        finish()
                    },
                    onTriggerSosNow = {
                        lastWasManualSos = true
                        alertUiState = FallAlertUiState.Sending
                    },
                    onRetrySend = {
                        coroutineScope.launch {
                            alertUiState = FallAlertUiState.Sending
                        }
                    },
                    onFinish = {
                        stopVibration()
                        LinkliveSessionService.notifyAlertResolved(this)
                        finish()
                    }
                )
            }
        }
    }

    private fun configureLockScreenAndWake() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            runCatching { keyguardManager?.requestDismissKeyguard(this, null) }
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    private fun triggerAlertPulse() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(260L, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(260L)
                }
            }
        }

        runCatching {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
        }
    }

    private fun stopVibration() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.cancel()
        }
    }

    override fun onDestroy() {
        stopVibration()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        super.onDestroy()
    }

    companion object {
        const val COUNTDOWN_SECONDS = 15
        private const val EXTRA_IMMEDIATE_SOS = "extra_immediate_sos"

        fun createIntent(context: Context, startImmediateSos: Boolean): Intent {
            return Intent(context, FallAlertActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_IMMEDIATE_SOS, startImmediateSos)
            }
        }
    }
}
