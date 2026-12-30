package io.github.z3taxd.palettewave.ui

import io.github.z3taxd.palettewave.WaveSettings.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class WaveformUiTest {
    @Test
    fun iosGeometryThickensBarsAndRespectsPauseCollapse() {
        val playingOut = FloatArray(GeometryTransition.COMPONENTS)
        val pausedOut = FloatArray(GeometryTransition.COMPONENTS)
        val levels = floatArrayOf(0.0f, 0.25f, 0.5f, 0.75f, 1.0f, 0.5f)

        WaveformGeometry.calculate(Style.IOS, levels, fallback = false, playing = true, heightScale = 1.4f, output = playingOut)
        WaveformGeometry.calculate(Style.IOS, levels, fallback = false, playing = false, heightScale = 1.4f, output = pausedOut)

        // Bar 4 (level=1.0) should be taller and 12% wider than bar 0 (level=0.0).
        assertTrue(playingOut[4 * 4] > playingOut[0])
        assertEquals(playingOut[0 + 1] * 1.12f, playingOut[4 * 4 + 1], 1e-4f)

        // When paused, every bar collapses to a dot (height == width == base).
        for (i in 0 until 6) {
            assertEquals(pausedOut[i * 4 + 1], pausedOut[i * 4], 1e-5f)
        }
    }

    @Test
    fun colorOsGeometryMatchesExact72x72VoicePrintCenters() {
        val out = FloatArray(GeometryTransition.COMPONENTS)
        val levels = floatArrayOf(0f, 0.5f, 1f, 0.5f, 0f, 1f)
        WaveformGeometry.calculate(Style.COLOROS, levels, fallback = false, playing = true, heightScale = 1.0f, output = out)
        val expectedX = floatArrayOf(9.831f, 20.008f, 30.435f, 40.737f, 51.633f, 62.018f)
        for (i in 0 until 6) {
            assertEquals(expectedX[i] / 72f, out[i * 4 + 3], 1e-5f)
            assertEquals(6f / 72f, out[i * 4 + 1], 1e-5f)
        }
    }

    @Test
    fun geometryTransitionInterpolatesLiveAndPauseDurations() {
        val linear = java.util.function.DoubleUnaryOperator { it }
        val tr = GeometryTransition(linear, linear)
        val a = FloatArray(GeometryTransition.COMPONENTS) { 0f }
        val b = FloatArray(GeometryTransition.COMPONENTS) { 1f }
        tr.reset(a)
        assertTrue(tr.transition(b, now = 100L, milliseconds = GeometryTransition.LIVE_DURATION_MS))
        assertTrue(tr.animating(140L))
        tr.evaluate(140L)
        assertEquals(0.5f, tr.shown[0], 1e-5f)
        assertFalse(tr.animating(180L))
        tr.evaluate(180L)
        assertEquals(1f, tr.shown[0], 1e-5f)
    }

    @Test
    fun fallbackFramesPinSixthBarAndStayInBounds() {
        val out = FloatArray(6)
        for (variant in 0..2) {
            for (step in 0..20) {
                FallbackFrames.sample(step / 20.0, variant, out)
                assertEquals(0f, out[5], 1e-6f)
                for (i in 0 until 5) {
                    assertTrue("Variant $variant step $step band $i out of range: ${out[i]}", out[i] in 0f..1.1f)
                }
            }
        }
    }

    @Test
    fun hspBrightnessAndBoxBlurPreserveConstantColor() {
        val pixels = intArrayOf(0x00000000, 0x00FFFFFF, 0x00FF0000, 0x0000FF00, 0x000000FF)
        val expected = (1.0 + sqrt(0.299) + sqrt(0.587) + sqrt(0.114)) / 5.0
        assertEquals(expected, ArtworkProcessor.computeHspBrightness(pixels), 1e-9)

        val size = 16
        val uniform = IntArray(size * size) { 0xFF336699.toInt() }
        val scratch = IntArray(size * size)
        ArtworkProcessor.blurInPlace(uniform, scratch, size, radius = 4)
        for (c in uniform) {
            assertEquals(0xFF336699.toInt(), c)
        }
    }
}
