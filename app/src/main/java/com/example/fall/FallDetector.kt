package com.example.fall

import kotlin.math.sqrt

/**
 * Constantes configurables del algoritmo de detección de caídas (Doble Confirmación).
 * Ajusta estos valores si necesitas calibrar la sensibilidad en distintos dispositivos.
 */
object FallDetectionConfig {
    /** Etapa 1: Pico mínimo de aceleración lineal (sin gravedad) para detectar un impacto (en g). */
    const val IMPACT_THRESHOLD_G = 2.5f

    /** Aceleración estándar de la gravedad (m/s²). */
    const val STANDARD_GRAVITY_MS2 = 9.81f

    /** Factor alpha del filtro pasa-altos para remover la gravedad (estándar Android). */
    const val HIGH_PASS_ALPHA = 0.8f

    /** Pausa breve tras el pico de impacto para dejar pasar el rebote mecánico (ms). */
    const val POST_IMPACT_SETTLE_MS = 250L

    /** Etapa 2: Ventana de monitoreo de inmovilidad tras el impacto (1.5 a 2 segundos). */
    const val IMMOBILITY_WINDOW_MS = 1_800L

    /** Desviación estándar máxima de la aceleración lineal (m/s²) para confirmar inmovilidad. */
    const val IMMOBILITY_MAX_STD_DEV_MS2 = 3.0f

    /** Aceleración lineal media máxima (m/s²) para descartar actividad continua (caminar/levantarse). */
    const val IMMOBILITY_MAX_MEAN_MS2 = 4.5f

    /** Mínimo de lecturas requeridas dentro de la ventana post-impacto para decidir con seguridad. */
    const val MIN_POST_IMPACT_SAMPLES = 5

    /** Tiempo de enfriamiento tras disparar una alerta para evitar duplicados (ms). */
    const val COOLDOWN_MS = 25_000L
}

data class FallEvent(
    val peakImpactG: Float,
    val postImpactStdDevMs2: Float,
    val postImpactMeanMs2: Float,
    val timestampMs: Long
)

/**
 * Detector de caídas de Doble Confirmación usando lecturas de TYPE_ACCELEROMETER (m/s²):
 *
 * 1. Filtro pasa-altos: remueve la gravedad (~9.81 m/s²) para trabajar exclusivamente con la
 *    aceleración lineal del movimiento.
 * 2. Etapa 1 (Detección de impacto): detecta un pico de aceleración lineal >= [impactThresholdG] (2.5g).
 * 3. Etapa 2 (Inmovilidad post-impacto): monitorea el movimiento durante los siguientes
 *    [immobilityWindowMs] (1.8 segundos). Si la desviación estándar es menor a
 *    [immobilityMaxStdDevMs2] (3 m/s²) y no hay movimiento continuo, confirma la caída.
 *    Si la persona sigue moviéndose (sentarse, agacharse y levantarse, caminar), cancela.
 */
class FallDetector(
    private val impactThresholdG: Float = FallDetectionConfig.IMPACT_THRESHOLD_G,
    private val highPassAlpha: Float = FallDetectionConfig.HIGH_PASS_ALPHA,
    private val postImpactSettleMs: Long = FallDetectionConfig.POST_IMPACT_SETTLE_MS,
    private val immobilityWindowMs: Long = FallDetectionConfig.IMMOBILITY_WINDOW_MS,
    private val immobilityMaxStdDevMs2: Float = FallDetectionConfig.IMMOBILITY_MAX_STD_DEV_MS2,
    private val immobilityMaxMeanMs2: Float = FallDetectionConfig.IMMOBILITY_MAX_MEAN_MS2,
    private val minPostImpactSamples: Int = FallDetectionConfig.MIN_POST_IMPACT_SAMPLES,
    private val cooldownMs: Long = FallDetectionConfig.COOLDOWN_MS
) {

    private enum class Stage {
        MONITORING_IMPACT,
        MONITORING_IMMOBILITY
    }

    private var stage: Stage = Stage.MONITORING_IMPACT

    // Estimación de gravedad mediante filtro pasa-bajos (para restarla en el pasa-altos)
    private var gravityX = 0f
    private var gravityY = FallDetectionConfig.STANDARD_GRAVITY_MS2
    private var gravityZ = 0f
    private var hasGravityEstimate = false

    private var impactDetectedAtMs = 0L
    private var peakImpactG = 0f
    private val postImpactMagnitudes = mutableListOf<Float>()

    private var lastTriggerTimestampMs = -cooldownMs

    fun reset() {
        stage = Stage.MONITORING_IMPACT
        impactDetectedAtMs = 0L
        peakImpactG = 0f
        postImpactMagnitudes.clear()
    }

    fun startCooldown(nowMs: Long) {
        lastTriggerTimestampMs = nowMs
        reset()
    }

    /**
     * Procesa una muestra cruda de TYPE_ACCELEROMETER (ax, ay, az en m/s²) y devuelve un [FallEvent]
     * únicamente cuando se cumplen ambas etapas: impacto fuerte + inmovilidad posterior.
     */
    fun onAccelerometerSample(
        ax: Float,
        ay: Float,
        az: Float,
        timestampMs: Long
    ): FallEvent? {
        val linearMagnitudeMs2 = extractLinearAccelerationMagnitude(ax, ay, az)
        val linearG = linearMagnitudeMs2 / FallDetectionConfig.STANDARD_GRAVITY_MS2

        if (timestampMs - lastTriggerTimestampMs < cooldownMs) {
            return null
        }

        when (stage) {
            Stage.MONITORING_IMPACT -> {
                if (linearG >= impactThresholdG) {
                    stage = Stage.MONITORING_IMMOBILITY
                    impactDetectedAtMs = timestampMs
                    peakImpactG = linearG
                    postImpactMagnitudes.clear()
                }
            }

            Stage.MONITORING_IMMOBILITY -> {
                if (linearG > peakImpactG) {
                    peakImpactG = linearG
                }

                val elapsedSinceImpact = timestampMs - impactDetectedAtMs
                if (elapsedSinceImpact < postImpactSettleMs) {
                    return null
                }

                postImpactMagnitudes.add(linearMagnitudeMs2)

                if (elapsedSinceImpact >= postImpactSettleMs + immobilityWindowMs) {
                    val event = evaluatePostImpactImmobility(timestampMs)
                    reset()
                    return event
                }
            }
        }

        return null
    }

    /**
     * Filtro pasa-altos estándar de Android para aislar la aceleración lineal sin gravedad.
     */
    private fun extractLinearAccelerationMagnitude(ax: Float, ay: Float, az: Float): Float {
        if (!hasGravityEstimate) {
            gravityX = ax
            gravityY = ay
            gravityZ = az
            hasGravityEstimate = true
            return 0f
        }

        gravityX = highPassAlpha * gravityX + (1f - highPassAlpha) * ax
        gravityY = highPassAlpha * gravityY + (1f - highPassAlpha) * ay
        gravityZ = highPassAlpha * gravityZ + (1f - highPassAlpha) * az

        val linearX = ax - gravityX
        val linearY = ay - gravityY
        val linearZ = az - gravityZ

        return sqrt(linearX * linearX + linearY * linearY + linearZ * linearZ)
    }

    private fun evaluatePostImpactImmobility(timestampMs: Long): FallEvent? {
        if (postImpactMagnitudes.size < minPostImpactSamples) {
            return null
        }

        var sum = 0.0
        for (value in postImpactMagnitudes) {
            sum += value
        }
        val mean = (sum / postImpactMagnitudes.size).toFloat()

        var varianceSum = 0.0
        for (value in postImpactMagnitudes) {
            val diff = value - mean
            varianceSum += diff * diff
        }
        val stdDev = sqrt(varianceSum / postImpactMagnitudes.size).toFloat()

        val isStill = stdDev < immobilityMaxStdDevMs2 && mean <= immobilityMaxMeanMs2
        if (!isStill) {
            return null
        }

        lastTriggerTimestampMs = timestampMs
        return FallEvent(
            peakImpactG = peakImpactG,
            postImpactStdDevMs2 = stdDev,
            postImpactMeanMs2 = mean,
            timestampMs = timestampMs
        )
    }
}
