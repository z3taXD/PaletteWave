package io.github.z3taxd.palettewave.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AppleDspAnalyzerTest {
    @Test
    fun matchesAppleReferenceGoldenVectors() {
        val analyzer = AppleDspAnalyzer()

        fun assertBars(name: String, pcm: FloatArray, expected: FloatArray) {
            val actual = analyzer.analyze(pcm)
            for (i in expected.indices) {
                assertEquals("$name band $i", expected[i], actual[i], 0.0002f)
            }
        }

        // silence
        assertBars(
            "silence",
            FloatArray(AppleDspAnalyzer.FRAMES),
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f),
        )

        // impulse_at_0 (Hann[0] == 0 -> all zeros)
        val imp0 = FloatArray(AppleDspAnalyzer.FRAMES).also { it[0] = 1f }
        assertBars("impulse_at_0", imp0, floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f))

        // impulse_at_512
        val imp512 = FloatArray(AppleDspAnalyzer.FRAMES).also { it[512] = 1f }
        assertBars(
            "impulse_at_512",
            imp512,
            floatArrayOf(0.03502168f, 0.03402354f, 0.08525729f, 0.14317799f, 0.24393292f, 0.30384594f),
        )

        // sine_100Hz_A0.5
        val s100 = FloatArray(AppleDspAnalyzer.FRAMES) { i ->
            (sin(2.0 * PI * 100.0 * i / AppleDspAnalyzer.SAMPLE_RATE) * 0.5).toFloat()
        }
        assertBars(
            "sine_100Hz_A0.5",
            s100,
            floatArrayOf(0.14535598f, 1.0f, 0.08742630f, 0.00307907f, 0.00044647f, 0.00006212f),
        )

        // sine_440Hz_A0.5
        val s440 = FloatArray(AppleDspAnalyzer.FRAMES) { i ->
            (sin(2.0 * PI * 440.0 * i / AppleDspAnalyzer.SAMPLE_RATE) * 0.5).toFloat()
        }
        assertBars(
            "sine_440Hz_A0.5",
            s440,
            floatArrayOf(0.00216903f, 0.00314160f, 0.96532446f, 0.04420258f, 0.00062046f, 0.00006420f),
        )

        // sine_1000Hz_A0.5
        val s1000 = FloatArray(AppleDspAnalyzer.FRAMES) { i ->
            (sin(2.0 * PI * 1000.0 * i / AppleDspAnalyzer.SAMPLE_RATE) * 0.5).toFloat()
        }
        assertBars(
            "sine_1000Hz_A0.5",
            s1000,
            floatArrayOf(0.00029865f, 0.00034774f, 0.00188506f, 0.86383003f, 0.00203618f, 0.00007234f),
        )

        // sine_6000Hz_A0.5
        val s6000 = FloatArray(AppleDspAnalyzer.FRAMES) { i ->
            (sin(2.0 * PI * 6000.0 * i / AppleDspAnalyzer.SAMPLE_RATE) * 0.5).toFloat()
        }
        assertBars(
            "sine_6000Hz_A0.5",
            s6000,
            floatArrayOf(0.00000442f, 0.00000392f, 0.00001334f, 0.00002844f, 0.00024839f, 0.67888242f),
        )
    }

    @Test
    fun pureSineTargetsExpectedBand() {
        val analyzer = AppleDspAnalyzer()
        val pcm = FloatArray(AppleDspAnalyzer.FRAMES) { i ->
            (sin(2.0 * PI * 900.0 * i / AppleDspAnalyzer.SAMPLE_RATE) * 0.15).toFloat()
        }
        val bands = analyzer.analyze(pcm)
        // 900 Hz / (48000 / 4096) = bin 76.8 -> band 3 ([44..127))
        assertTrue("Expected band 3 > 0.2, got ${bands.contentToString()}", bands[3] > 0.2f)
        for (i in bands.indices) {
            assertTrue("Band $i must be in [0, 1]", bands[i] in 0f..1f)
            if (i != 3) {
                assertTrue("Leakage into band $i too high: ${bands[i]}", bands[i] < 0.02f)
            }
        }
    }

    @Test
    fun secondHalfOfBlockIsIgnoredByHannWindow() {
        val analyzer = AppleDspAnalyzer()
        val pcm = FloatArray(AppleDspAnalyzer.FRAMES)
        pcm.fill(1f, AppleDspAnalyzer.WINDOW, AppleDspAnalyzer.FRAMES)
        val bands = analyzer.analyze(pcm)
        for (b in bands) assertEquals(0f, b, 1e-6f)
    }

    @Test
    fun nonFiniteSamplesProduceSilence() {
        val analyzer = AppleDspAnalyzer()
        val pcm = FloatArray(AppleDspAnalyzer.FRAMES) { Float.NaN }
        val bands = analyzer.analyze(pcm)
        for (b in bands) assertEquals(0f, b, 1e-6f)
    }

    @Test
    fun ultrasonicBinsAtOrAbove852AreIgnored() {
        val mags = FloatArray(AppleDspAnalyzer.WINDOW)
        mags[13] = 0.1f
        val lowBand = AppleDspAnalyzer.mapBands(mags)
        assertTrue(lowBand[2] > 0f)
        assertEquals(0f, lowBand[0], 1e-6f)
        assertEquals(0f, lowBand[5], 1e-6f)

        mags.fill(0f)
        mags[852] = 1.0f
        val ultra = AppleDspAnalyzer.mapBands(mags)
        for (b in ultra) assertEquals(0f, b, 1e-6f)
    }

    @Test
    fun visualizerAnalyzerDetectsBassAndSilence() {
        val vis = VisualizerDspAnalyzer(1024, 48_000)
        val silent = ByteArray(1024) { 128.toByte() }
        val silentOut = vis.analyze(silent, 0.033f, 20f)
        for (v in silentOut) assertEquals(0f, v, 1e-6f)

        val bass = ByteArray(1024) { i ->
            val s = sin(2.0 * PI * 80.0 * i / 48_000.0)
            (128 + (s * 90.0).toInt()).coerceIn(0, 255).toByte()
        }
        val bassOut = vis.analyze(bass, 0.033f, 20f)
        assertTrue("Expected bass band 0 > 0.5, got ${bassOut.contentToString()}", bassOut[0] > 0.5f)
        assertTrue("Expected treble band 5 < 0.1, got ${bassOut[5]}", bassOut[5] < 0.1f)
    }
}
