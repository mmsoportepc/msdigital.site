package com.example

import com.example.fall.FallDetectionConfig
import com.example.fall.FallDetector
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FallDetectorTest {

    private val g = FallDetectionConfig.STANDARD_GRAVITY_MS2

    @Test
    fun `detects real fall with strong linear impact followed by immobility`() {
        val detector = FallDetector()
        var t = 1_000L

        // Upright at rest (gravity = 1g on Y) -> linear acceleration ~0
        repeat(5) {
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
            t += 200L
        }

        // Stage 1: Strong impact (~3.5g linear spike on X+Y)
        assertNull(detector.onAccelerometerSample(3.6f * g, g, 0f, t))

        // Stage 2: Person lies motionless on the floor (phone now horizontal: gravity on Z)
        var detectedEvent = detector.onAccelerometerSample(0f, 0f, g, t + 200L)
        t += 200L
        repeat(12) {
            t += 200L
            val evt = detector.onAccelerometerSample(0f, 0f, g, t)
            if (evt != null) {
                detectedEvent = evt
            }
        }

        assertNotNull("Expected fall event after >2.5g impact and 1.8s immobility", detectedEvent)
    }

    @Test
    fun `ignores sitting down fast or bending down without high linear impact`() {
        val detector = FallDetector()
        var t = 1_000L

        repeat(5) {
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
            t += 200L
        }

        // Sitting down briskly (~1.2g linear acceleration) then resting
        assertNull(detector.onAccelerometerSample(0f, 2.2f * g, 0f, t))
        repeat(12) {
            t += 200L
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
        }
    }

    @Test
    fun `cancels fall detection when user keeps moving after impact`() {
        val detector = FallDetector()
        var t = 1_000L

        repeat(5) {
            assertNull(detector.onAccelerometerSample(0f, g, 0f, t))
            t += 200L
        }

        // Strong bump (>2.5g linear)
        assertNull(detector.onAccelerometerSample(3.6f * g, g, 0f, t))

        // Post-impact: person walks / gets up immediately (oscillating linear motion -> stdDev > 3 m/s^2)
        val walkingSamples = listOf(0f, 1.3f * g, -0.9f * g, 1.5f * g, -0.8f * g, 1.4f * g, 0f, 1.2f * g, -0.7f * g, 1.1f * g, 0.2f * g, 1.3f * g)
        for (extraY in walkingSamples) {
            t += 200L
            assertNull(detector.onAccelerometerSample(extraY * 0.5f, g + extraY, 0f, t))
        }
    }
}
