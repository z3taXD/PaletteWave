package io.github.z3taxd.palettewave.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure-Kotlin implementation of Apple's six-band Dynamic Island waveform DSP pipeline
 * (matching HyperWave's validated reference formula at 48 kHz mono PCM):
 *
 * - 4096-frame block stride; first 2048 frames weighted by a periodic Hann window,
 *   remaining 2048 frames zero-padded.
 * - 4096-point in-place radix-2 FFT with precomputed twiddle factors (zero per-block allocation).
 * - vDSP scaling (`4 / 2048`) with DC and Nyquist packed into bin 0.
 * - Six perceptual frequency bands [0..6), [6..13), [13..44), [44..127), [127..383), [383..852).
 * - Non-linear fourth-order polynomial transfer curve producing bar levels in [0, 1].
 */
class AppleDspAnalyzer {
    private val window = FloatArray(WINDOW) { n ->
        (0.5 * (1.0 - cos(2.0 * PI * n / WINDOW))).toFloat()
    }
    private val bitRev = IntArray(FRAMES).also { table ->
        val bits = Integer.numberOfTrailingZeros(FRAMES)
        for (i in 0 until FRAMES) {
            table[i] = Integer.reverse(i) ushr (32 - bits)
        }
    }
    private val twiddleRe = FloatArray(FRAMES / 2)
    private val twiddleIm = FloatArray(FRAMES / 2)

    private val re = FloatArray(FRAMES)
    private val im = FloatArray(FRAMES)
    internal val magnitudes = FloatArray(WINDOW)

    init {
        for (k in 0 until FRAMES / 2) {
            val angle = -2.0 * PI * k / FRAMES
            twiddleRe[k] = cos(angle).toFloat()
            twiddleIm[k] = sin(angle).toFloat()
        }
    }

    fun analyze(pcm: FloatArray, out: FloatArray = FloatArray(BANDS)): FloatArray {
        return analyzeBins(pcm, EDGES[BANDS], out)
    }

    internal fun analyzeBins(pcm: FloatArray, bins: Int, out: FloatArray = FloatArray(BANDS)): FloatArray {
        require(pcm.size == FRAMES) { "Expected exactly $FRAMES mono frames at 48000 Hz" }
        require(out.size >= BANDS) { "Output array must hold at least $BANDS bands" }
        require(bins in 1..WINDOW) { "Bin count out of range: $bins" }

        for (i in 0 until FRAMES) {
            val dst = bitRev[i]
            val s = if (i < WINDOW && pcm[i].isFinite()) pcm[i] * window[i] else 0f
            re[dst] = s
            im[dst] = 0f
        }

        var halfLen = 1
        var step = FRAMES / 2
        while (halfLen < FRAMES) {
            val len = halfLen shl 1
            var i = 0
            while (i < FRAMES) {
                var tw = 0
                for (k in 0 until halfLen) {
                    val wr = twiddleRe[tw]
                    val wi = twiddleIm[tw]
                    val a = i + k
                    val b = a + halfLen
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                    tw += step
                }
                i += len
            }
            halfLen = len
            step = step ushr 1
        }

        // vDSP real-forward output is 2x a standard unscaled FFT; 2/2048 becomes 4/2048.
        val scale = 4f / WINDOW.toFloat()
        for (k in 1 until bins) {
            magnitudes[k] = hypot(re[k], im[k]) * scale
        }
        // vDSP packs DC and Nyquist into the real/imaginary components of bin 0.
        magnitudes[0] = hypot(re[0], re[WINDOW]) * scale

        mapBands(magnitudes, out)
        return out
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAMES = 4096
        const val WINDOW = 2048
        const val BANDS = 6
        val EDGES = intArrayOf(0, 6, 13, 44, 127, 383, 852)

        fun mapBands(magnitudes: FloatArray, out: FloatArray = FloatArray(BANDS)): FloatArray {
            for (band in 0 until BANDS) {
                var sum = 0f
                for (k in EDGES[band] until EDGES[band + 1]) {
                    sum += magnitudes[k]
                }
                val x = ((0.6f * sum).toDouble().pow(0.4).toFloat()) * (1f - 0.05f * band)
                val x2 = x * x
                val x3 = x2 * x
                val x4 = x2 * x2
                val poly = x * 3.8408f + x2 * -8.1824f + x3 * 7.7723f + x4 * -2.4307f
                val value = x * poly
                out[band] = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            }
            return out
        }
    }
}
