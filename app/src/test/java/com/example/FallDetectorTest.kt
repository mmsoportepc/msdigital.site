package com.example

import com.example.fall.FallDetectionConfig
import com.example.fall.FallDetectionState
import com.example.fall.FallDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FallDetectorTest {

    private val g = FallDetectionConfig.STANDARD_GRAVITY_MS2

    @Test
    fun `transitions to ALERTED after 250ms free fall, 3_3g+ impact, 1s dazed wait, and 3s stillness`() {
        val detector = FallDetector()
        assertEquals(FallDetectionState.MONITORING, detector.currentState)
        var t = 1_000L

        // At rest (1g)
        repeat(5) {
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
            t += 60L
        }

        // Real free-fall (~0.2g <= 0.40g) for 300ms (>= 250ms)
        repeat(6) {
            assertNull(detector.onAccelerometerSample(0.1f * g, 0.15f * g, 0.05f * g, t))
            t += 60L
        }

        // Strong impact (> 3.3g)
        val impactTime = t
        assertNull(detector.onAccelerometerSample(3.6f * g, 0.4f * g, 0.4f * g, impactTime))

        // 1 second dazed period with minor body settling oscillations (<= 1.35g)
        t += 120L
        assertNull(detector.onAccelerometerSample(0.4f * g, 1.3f * g, 0f, t))
        while (t - impactTime < 960L) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0.1f * g, 1.15f * g, 0.1f * g, t))
        }

        // Should NOT trigger during the first 2.5 seconds of stillness (< 3s)
        var triggeredBeforeThreeSeconds = false
        repeat(42) {
            t += 60L
            val evt = detector.onAccelerometerSample(0f, 0f, 1.02f * g, t)
            if (evt != null && (t - (impactTime + 1_000L)) < 3_000L) {
                triggeredBeforeThreeSeconds = true
            }
        }
        assertEquals(false, triggeredBeforeThreeSeconds)

        // Complete 3 full consecutive seconds of stillness near 1g -> triggers ALERTED
        var detectedEvent: com.example.fall.FallEvent? = null
        repeat(15) {
            t += 60L
            val evt = detector.onAccelerometerSample(0f, 0f, 1.01f * g, t)
            if (evt != null) {
                detectedEvent = evt
            }
        }

        val event = requireNotNull(detectedEvent) {
            "Expected FallEvent after 1s dazed wait + 3s stillness"
        }
        assertEquals(FallDetectionState.ALERTED, detector.currentState)
        assertTrue(event.peakImpactG > 3.3f)
        assertTrue(event.stillnessAvgG in 0.9f..1.1f)
    }

    @Test
    fun `cancels during 1 second dazed period if strong active movement continues`() {
        val detector = FallDetector()
        var t = 1_000L

        // 300ms free-fall + 3.6g impact
        repeat(6) {
            assertNull(detector.onAccelerometerSample(0.1f * g, 0.1f * g, 0f, t))
            t += 60L
        }
        assertNull(detector.onAccelerometerSample(3.6f * g, 0f, 0f, t))

        // Initial 200ms rebound, then sustained active movement (> 1.65g for >= 250ms)
        t += 220L
        repeat(6) {
            assertNull(detector.onAccelerometerSample(1.85f * g, 0f, 0f, t))
            t += 60L
        }

        // Even if quiet afterwards for 4 seconds, candidate was already cancelled
        repeat(70) {
            assertNull(detector.onAccelerometerSample(0f, 0f, g, t))
            t += 60L
        }

        assertEquals(FallDetectionState.MONITORING, detector.currentState)
    }

    @Test
    fun `rejects moderate impacts below 3_3g such as sitting down hard`() {
        val detector = FallDetector()
        var t = 1_000L

        // Even with a dip, a 2.8g bump must NOT qualify as > 3.3g impact
        repeat(6) {
            assertNull(detector.onAccelerometerSample(0.15f * g, 0f, 0f, t))
            t += 60L
        }
        assertNull(detector.onAccelerometerSample(2.8f * g, 0f, 0f, t))
        repeat(80) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
        }

        assertEquals(FallDetectionState.MONITORING, detector.currentState)
    }

    @Test
    fun `ignores impact without prior 250ms free fall such as hitting table`() {
        val detector = FallDetector()
        var t = 1_000L

        // Normal 1g followed immediately by 4.2g table slam (no free-fall)
        repeat(5) {
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
            t += 60L
        }
        assertNull(detector.onAccelerometerSample(4.2f * g, 0f, 0f, t))
        repeat(80) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
        }
        assertEquals(FallDetectionState.MONITORING, detector.currentState)

        // Short 120ms dip (< 250ms) followed by 3.8g impact
        repeat(3) {
            assertNull(detector.onAccelerometerSample(0.2f * g, 0f, 0f, t))
            t += 60L
        }
        assertNull(detector.onAccelerometerSample(3.8f * g, 0f, 0f, t))
        repeat(80) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
        }
        assertEquals(FallDetectionState.MONITORING, detector.currentState)
    }

    @Test
    fun `cancels alert if person moves during 3 second stillness verification`() {
        val detector = FallDetector()
        var t = 1_000L

        // 300ms free-fall + 3.6g impact
        repeat(6) {
            assertNull(detector.onAccelerometerSample(0.1f * g, 0.1f * g, 0f, t))
            t += 60L
        }
        assertNull(detector.onAccelerometerSample(3.6f * g, 0f, 0f, t))

        // 1s dazed wait + 2s still
        repeat(50) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0f, 0f, g, t))
        }

        // Person stands up / moves arm (~1.45g, outside 1g ± 0.28g) at ~2s of stillness
        assertNull(detector.onAccelerometerSample(1.45f * g, 0f, 0f, t + 60L))
        t += 60L

        // Remaining stillness samples must NOT trigger because movement cancelled the candidate
        repeat(40) {
            t += 60L
            assertNull(detector.onAccelerometerSample(0f, 0f, g, t))
        }

        assertEquals(FallDetectionState.MONITORING, detector.currentState)
    }

    @Test
    fun `COOLDOWN ignores all sensor readings for 15 seconds then returns to MONITORING`() {
        val detector = FallDetector()
        detector.enterCooldown(nowMs = 1_000L)
        assertEquals(FallDetectionState.COOLDOWN, detector.currentState)

        // At 12s elapsed (< 15s), still in COOLDOWN
        assertNull(detector.onAccelerometerSample(0.1f * g, 0f, 0f, 13_000L))
        assertEquals(FallDetectionState.COOLDOWN, detector.currentState)

        // At 15_999ms (< 15s from 1_000ms), still in COOLDOWN
        assertNull(detector.onAccelerometerSample(3.8f * g, 0f, 0f, 15_999L))
        assertEquals(FallDetectionState.COOLDOWN, detector.currentState)

        // At 16_000ms (15s elapsed), returns to MONITORING
        assertNull(detector.onAccelerometerSample(0f, g, 0f, 16_000L))
        assertEquals(FallDetectionState.MONITORING, detector.currentState)
    }
}
