package com.example.fall

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Estados explícitos de la máquina de estados del detector de caídas.
 */
enum class FallDetectionState {
    /** Monitoreo normal del acelerómetro buscando caída libre + impacto + espera + quietud. */
    MONITORING,

    /** Posible caída confirmada: pantalla de cuenta regresiva de 15 segundos activa. */
    ALERTED,

    /** Enfriamiento tras cancelar o enviar una alerta: ignora el sensor durante 15 segundos. */
    COOLDOWN
}

/**
 * Constantes numéricas calibradas según literatura técnica de detección de caídas en smartphones.
 */
object FallDetectionConfig {
    /** Gravedad estándar terrestre (m/s²). */
    const val STANDARD_GRAVITY_MS2 = 9.81f

    /** Filtro de caída libre real: aceleración total cercana a 0g (en g). */
    const val FREE_FALL_THRESHOLD_G = 0.40f

    /** Duración mínima sostenida en caída libre (200–300 ms). */
    const val MIN_FREE_FALL_DURATION_MS = 250L

    /** Ventana máxima tras terminar la caída libre para registrar el impacto (ms). */
    const val IMPACT_WINDOW_AFTER_FREE_FALL_MS = 800L

    /** Umbral de impacto alto para el vector suma de aceleración (rango seguro 3.0g–3.5g). */
    const val IMPACT_THRESHOLD_G = 3.3f

    /** Espera obligatoria post-impacto ("Dazed Period") antes de chequear quietud (1 segundo). */
    const val POST_IMPACT_DAZED_MS = 1_000L

    /** Margen inicial para el rebote físico inmediato del impacto (ms). */
    const val IMPACT_REBOUND_GRACE_MS = 200L

    /** Movimiento activo durante el dazed period que cancela la alerta (en g). */
    const val DAZED_MOVEMENT_CANCEL_THRESHOLD_G = 1.65f

    /** Tiempo sostenido de movimiento fuerte durante el dazed period para cancelar (ms). */
    const val DAZED_MOVEMENT_MAX_MS = 250L

    /** Pico extremo inmediato durante el dazed period tras el rebote inicial que cancela (en g). */
    const val DAZED_HARD_MOVEMENT_THRESHOLD_G = 2.2f

    /** Ventana consecutiva de inmovilidad requerida tras el segundo de espera (3 segundos). */
    const val STILLNESS_DURATION_MS = 3_000L

    /** Gravedad esperada en reposo (1g). */
    const val STILLNESS_TARGET_GRAVITY_G = 1.0f

    /** Tolerancia máxima alrededor de 1g durante los 3s de inmovilidad (0.72g–1.28g). */
    const val STILLNESS_TOLERANCE_G = 0.28f

    /** Duración del estado COOLDOWN ignorando completamente el sensor (15 segundos). */
    const val COOLDOWN_DURATION_MS = 15_000L

    /** Tiempo de respaldo por si ALERTED no recibe confirmación externa. */
    const val ALERTED_SAFETY_TIMEOUT_MS = 60_000L
}

data class FallEvent(
    val minFreeFallG: Float,
    val freeFallDurationMs: Long,
    val peakImpactG: Float,
    val stillnessAvgG: Float,
    val stillnessMaxDeviationG: Float,
    val timestampMs: Long
)

/**
 * Máquina de estados para detección precisa de caídas:
 * - MONITORING:
 *   1) Caída libre real (<= 0.40g durante >= 250 ms).
 *   2) Impacto fuerte (> 3.3g) dentro de la ventana posterior.
 *   3) Dazed period obligatorio de 1 segundo completo tras el impacto (cancela si hay movimiento activo).
 *   4) Confirmación de inmovilidad cercana a 1g durante 3 segundos consecutivos (cancela ante cualquier movimiento significativo).
 * - ALERTED: mantiene la alerta activa mientras corre la cuenta regresiva de 15s.
 * - COOLDOWN: ignora por completo el acelerómetro durante 15 segundos y luego vuelve a MONITORING.
 */
class FallDetector(
    private val freeFallThresholdG: Float = FallDetectionConfig.FREE_FALL_THRESHOLD_G,
    private val minFreeFallDurationMs: Long = FallDetectionConfig.MIN_FREE_FALL_DURATION_MS,
    private val impactWindowMs: Long = FallDetectionConfig.IMPACT_WINDOW_AFTER_FREE_FALL_MS,
    private val impactThresholdG: Float = FallDetectionConfig.IMPACT_THRESHOLD_G,
    private val postImpactDazedMs: Long = FallDetectionConfig.POST_IMPACT_DAZED_MS,
    private val impactReboundGraceMs: Long = FallDetectionConfig.IMPACT_REBOUND_GRACE_MS,
    private val dazedMovementThresholdG: Float = FallDetectionConfig.DAZED_MOVEMENT_CANCEL_THRESHOLD_G,
    private val dazedMovementMaxMs: Long = FallDetectionConfig.DAZED_MOVEMENT_MAX_MS,
    private val dazedHardMovementThresholdG: Float = FallDetectionConfig.DAZED_HARD_MOVEMENT_THRESHOLD_G,
    private val stillnessDurationMs: Long = FallDetectionConfig.STILLNESS_DURATION_MS,
    private val stillnessToleranceG: Float = FallDetectionConfig.STILLNESS_TOLERANCE_G,
    private val cooldownDurationMs: Long = FallDetectionConfig.COOLDOWN_DURATION_MS
) {

    private enum class MonitoringPhase {
        IDLE,
        IN_FREE_FALL,
        AWAITING_IMPACT,
        POST_IMPACT_DAZED,
        VERIFYING_STILLNESS
    }

    var currentState: FallDetectionState = FallDetectionState.MONITORING
        private set

    private var phase: MonitoringPhase = MonitoringPhase.IDLE

    // Seguimiento de caída libre
    private var freeFallStartMs: Long = 0L
    private var lastFreeFallSampleMs: Long = 0L
    private var qualifiedFreeFallDurationMs: Long = 0L
    private var minFreeFallG: Float = 1f

    // Seguimiento de impacto y dazed period (1 segundo)
    private var impactTimestampMs: Long = 0L
    private var peakImpactG: Float = 0f
    private var dazedMovementStartMs: Long = -1L
    private var lastDazedMovementSampleMs: Long = -1L

    // Seguimiento de inmovilidad consecutiva (3 segundos cercanos a 1g)
    private var stillnessStartMs: Long = 0L
    private var stillnessSamplesSumG: Float = 0f
    private var stillnessSampleCount: Int = 0
    private var stillnessMaxDeviationG: Float = 0f

    // Temporizadores de estados ALERTED y COOLDOWN
    private var alertedAtMs: Long = 0L
    private var cooldownStartMs: Long = 0L

    fun resetToMonitoring() {
        currentState = FallDetectionState.MONITORING
        resetMonitoringBuffers()
    }

    fun enterCooldown(nowMs: Long) {
        currentState = FallDetectionState.COOLDOWN
        cooldownStartMs = nowMs
        resetMonitoringBuffers()
    }

    private fun resetMonitoringBuffers() {
        phase = MonitoringPhase.IDLE
        freeFallStartMs = 0L
        lastFreeFallSampleMs = 0L
        qualifiedFreeFallDurationMs = 0L
        minFreeFallG = 1f
        impactTimestampMs = 0L
        peakImpactG = 0f
        dazedMovementStartMs = -1L
        lastDazedMovementSampleMs = -1L
        stillnessStartMs = 0L
        stillnessSamplesSumG = 0f
        stillnessSampleCount = 0
        stillnessMaxDeviationG = 0f
    }

    /**
     * Procesa una muestra de TYPE_ACCELEROMETER (m/s²).
     * Devuelve un [FallEvent] únicamente cuando la máquina pasa de MONITORING a ALERTED.
     */
    fun onAccelerometerSample(
        ax: Float,
        ay: Float,
        az: Float,
        timestampMs: Long
    ): FallEvent? {
        when (currentState) {
            FallDetectionState.COOLDOWN -> {
                if (timestampMs - cooldownStartMs >= cooldownDurationMs) {
                    resetToMonitoring()
                }
                return null
            }

            FallDetectionState.ALERTED -> {
                if (timestampMs - alertedAtMs >= FallDetectionConfig.ALERTED_SAFETY_TIMEOUT_MS) {
                    enterCooldown(timestampMs)
                }
                return null
            }

            FallDetectionState.MONITORING -> {
                return processMonitoringSample(ax, ay, az, timestampMs)
            }
        }
    }

    private fun processMonitoringSample(
        ax: Float,
        ay: Float,
        az: Float,
        timestampMs: Long
    ): FallEvent? {
        val svmG = sqrt(ax * ax + ay * ay + az * az) / FallDetectionConfig.STANDARD_GRAVITY_MS2

        when (phase) {
            MonitoringPhase.IDLE -> {
                if (svmG <= freeFallThresholdG) {
                    phase = MonitoringPhase.IN_FREE_FALL
                    freeFallStartMs = timestampMs
                    lastFreeFallSampleMs = timestampMs
                    minFreeFallG = svmG
                }
            }

            MonitoringPhase.IN_FREE_FALL -> {
                if (svmG <= freeFallThresholdG) {
                    lastFreeFallSampleMs = timestampMs
                    if (svmG < minFreeFallG) {
                        minFreeFallG = svmG
                    }
                } else {
                    val hasMultipleFreeFallSamples = lastFreeFallSampleMs > freeFallStartMs
                    val totalFreeFallSpanMs = timestampMs - freeFallStartMs
                    if (hasMultipleFreeFallSamples && totalFreeFallSpanMs >= minFreeFallDurationMs) {
                        qualifiedFreeFallDurationMs = totalFreeFallSpanMs
                        if (svmG > impactThresholdG) {
                            startPostImpactDazedPeriod(timestampMs, svmG)
                        } else {
                            phase = MonitoringPhase.AWAITING_IMPACT
                        }
                    } else {
                        resetMonitoringBuffers()
                    }
                }
            }

            MonitoringPhase.AWAITING_IMPACT -> {
                if (timestampMs - lastFreeFallSampleMs > impactWindowMs) {
                    resetMonitoringBuffers()
                    return null
                }

                if (svmG > impactThresholdG) {
                    startPostImpactDazedPeriod(timestampMs, svmG)
                }
            }

            MonitoringPhase.POST_IMPACT_DAZED -> {
                if (svmG > peakImpactG) {
                    peakImpactG = svmG
                }

                val elapsedSinceImpact = timestampMs - impactTimestampMs
                if (elapsedSinceImpact < postImpactDazedMs) {
                    // Tras el rebote físico inicial (~200ms), cancelar si hay movimiento activo claro
                    if (elapsedSinceImpact >= impactReboundGraceMs) {
                        if (svmG > dazedHardMovementThresholdG) {
                            resetMonitoringBuffers()
                            return null
                        }
                        if (svmG > dazedMovementThresholdG) {
                            if (dazedMovementStartMs < 0L || (timestampMs - lastDazedMovementSampleMs) > 300L) {
                                dazedMovementStartMs = timestampMs
                            }
                            lastDazedMovementSampleMs = timestampMs
                            if (timestampMs - dazedMovementStartMs >= dazedMovementMaxMs) {
                                resetMonitoringBuffers()
                                return null
                            }
                        } else {
                            dazedMovementStartMs = -1L
                        }
                    }
                    return null
                }

                // Se completó 1 segundo completo post-impacto: inicia verificación de 3s de quietud
                phase = MonitoringPhase.VERIFYING_STILLNESS
                stillnessStartMs = timestampMs
                stillnessSamplesSumG = 0f
                stillnessSampleCount = 0
                stillnessMaxDeviationG = 0f
                return evaluateStillnessSample(svmG, timestampMs)
            }

            MonitoringPhase.VERIFYING_STILLNESS -> {
                return evaluateStillnessSample(svmG, timestampMs)
            }
        }

        return null
    }

    private fun evaluateStillnessSample(svmG: Float, timestampMs: Long): FallEvent? {
        val deviation = abs(svmG - FallDetectionConfig.STILLNESS_TARGET_GRAVITY_G)
        if (deviation > stillnessToleranceG) {
            // Movimiento significativo durante los 3 segundos consecutivos: falsa alarma
            resetMonitoringBuffers()
            return null
        }

        stillnessSamplesSumG += svmG
        stillnessSampleCount += 1
        if (deviation > stillnessMaxDeviationG) {
            stillnessMaxDeviationG = deviation
        }

        if (timestampMs - stillnessStartMs >= stillnessDurationMs) {
            val avgStillnessG = if (stillnessSampleCount > 0) {
                stillnessSamplesSumG / stillnessSampleCount
            } else {
                svmG
            }
            val event = FallEvent(
                minFreeFallG = minFreeFallG,
                freeFallDurationMs = qualifiedFreeFallDurationMs,
                peakImpactG = peakImpactG,
                stillnessAvgG = avgStillnessG,
                stillnessMaxDeviationG = stillnessMaxDeviationG,
                timestampMs = timestampMs
            )
            currentState = FallDetectionState.ALERTED
            alertedAtMs = timestampMs
            resetMonitoringBuffers()
            return event
        }

        return null
    }

    private fun startPostImpactDazedPeriod(timestampMs: Long, impactG: Float) {
        phase = MonitoringPhase.POST_IMPACT_DAZED
        impactTimestampMs = timestampMs
        peakImpactG = impactG
        dazedMovementStartMs = -1L
        lastDazedMovementSampleMs = -1L
    }
}
