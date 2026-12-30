package io.github.z3taxd.palettewave.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Six-band Hann-windowed FFT analyzer for Android's 8-bit Visualizer waveform fallback.
 * Uses adaptive per-band peak tracking so the spectrum stays responsive across volume levels.
 */
class VisualizerDspAnalyzer(
    private val captureSize: Int,
    sampleRateHz: Int,
) {
    private val win = FloatArray(captureSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (captureSize - 1))).toFloat()
    }
    private val re = FloatArray(captureSize)
    private val im = FloatArray(captureSize)
    private val lo = IntArray(AppleDspAnalyzer.BANDS)
    private val hi = IntArray(AppleDspAnalyzer.BANDS)
    private val peakDb = FloatArray(AppleDspAnalyzer.BANDS) { PEAK_FLOOR_DB }

    init {
        require(captureSize > 0 && (captureSize and (captureSize - 1)) == 0) {
            "Visualizer captureSize must be a power of 2: $captureSize"
        }
        val fs = sampleRateHz.coerceAtLeast(8_000)
        for (b in 0 until AppleDspAnalyzer.BANDS) {
            lo[b] = max(1, (EDGES_HZ[b] * captureSize / fs).roundToInt())
            hi[b] = min(
                captureSize / 2 - 1,
                max(lo[b], (EDGES_HZ[b + 1] * captureSize / fs).roundToInt() - 1),
            )
        }
    }

    fun analyze(
        waveform: ByteArray,
        dtSeconds: Float,
        rangeDb: Float,
        out: FloatArray = FloatArray(AppleDspAnalyzer.BANDS),
    ): FloatArray {
        var sumSq = 0.0
        for (i in 0 until captureSize) {
            val x = ((waveform[i].toInt() and 0xFF) - 128) / 128f
            sumSq += x * x
            re[i] = x * win[i]
            im[i] = 0f
        }
        val rms = sqrt(sumSq / captureSize).toFloat()
        if (rms < SILENCE_RMS) {
            out.fill(0f)
            return out
        }

        fftInPlace(re, im)
        val clampedRange = rangeDb.coerceIn(10f, 40f)
        val dt = dtSeconds.coerceIn(0.004f, 0.25f)

        for (b in 0 until AppleDspAnalyzer.BANDS) {
            var energy = 0.0
            for (k in lo[b]..hi[b]) {
                energy += re[k] * re[k] + im[k] * im[k]
            }
            energy /= (hi[b] - lo[b] + 1)
            val db = (10.0 * log10(energy / captureSize + 1e-12)).toFloat()
            peakDb[b] = max(max(db, peakDb[b] - PEAK_DECAY_DB_PER_SEC * dt), PEAK_FLOOR_DB)
            val floor = max(peakDb[b] - clampedRange, QUANTIZATION_NOISE_GATE_DB)
            val span = max(6f, peakDb[b] - floor)
            val norm = ((db - floor) / span).coerceIn(0f, 1f)
            out[b] = norm.toDouble().pow(1.35).toFloat()
        }
        return out
    }

    fun reset() {
        peakDb.fill(PEAK_FLOOR_DB)
    }

    companion object {
        private val EDGES_HZ = floatArrayOf(35f, 120f, 300f, 800f, 2200f, 6000f, 14000f)
        private const val PEAK_DECAY_DB_PER_SEC = 3.0f
        private const val PEAK_FLOOR_DB = -32f
        // 8-bit unsigned Visualizer waveform quantization floor sits near -57 dB on quiet bands.
        private const val QUANTIZATION_NOISE_GATE_DB = -52f
        private const val SILENCE_RMS = 1.5f / 128f

        internal fun fftInPlace(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while ((j and bit) != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val half = len shr 1
                val ang = -2.0 * PI / len
                val wr = cos(ang).toFloat()
                val wi = sin(ang).toFloat()
                var i = 0
                while (i < n) {
                    var cr = 1f
                    var ci = 0f
                    for (k in 0 until half) {
                        val a = i + k
                        val b = a + half
                        val xr = re[b] * cr - im[b] * ci
                        val xi = re[b] * ci + im[b] * cr
                        re[b] = re[a] - xr
                        im[b] = im[a] - xi
                        re[a] += xr
                        im[a] += xi
                        val nextCr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = nextCr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
