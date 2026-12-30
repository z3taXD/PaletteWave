package io.github.z3taxd.palettewave.ui

import io.github.z3taxd.palettewave.WaveSettings.Style
import kotlin.math.round

/**
 * Target geometry for six bars in normalized square [0..1] coordinates:
 * per bar -> (height, width, cornerRadius, centerX).
 *
 * Normalized coordinates allow a single shared [GeometryTransition] to drive any number of
 * Fluid Cloud capsule or expanded card surfaces simultaneously at their own pixel sizes.
 */
internal object WaveformGeometry {
    // Verified ColorOS 17 voice_print_dark Lottie geometry (72x72 canvas).
    private const val COLOROS_CANVAS = 72f
    private val COLOROS_BAR_X = floatArrayOf(9.831f, 20.008f, 30.435f, 40.737f, 51.633f, 62.018f)
    private const val COLOROS_BAR_W = 6f
    private const val COLOROS_BAR_MIN = 6f
    private const val COLOROS_BAR_MAX = 43f

    // Inset iOS bars slightly inside ColorOS's 72x72 Lottie box so they visually match the
    // stock horizontal margin inside the Fluid Cloud capsule without clipping on thickening.
    private const val IOS_INSET_SCALE = 0.86f

    fun calculate(
        style: Style,
        levels: FloatArray,
        fallback: Boolean,
        playing: Boolean,
        heightScale: Float,
        output: FloatArray,
    ) {
        if (style.usesIosGeometry) {
            val s = IOS_INSET_SCALE
            val offsetX = (1f - s) * 0.5f
            val base = s * 5f / 48f
            val slot = base * 1.12f
            val pitch = slot + (s - 6f * slot) / 5f
            for (i in 0 until 6) {
                val off = i * 4
                val v = if (playing) levels[i].coerceIn(0f, 1f) else 0f
                val canned = fallback && i < 5
                val width = (if (canned) s / 8f else base) * (1f + 0.12f * v)
                val rawHeight = maxOf(base, v * s * (44.718f / 66f))
                val scaledHeight = if (playing) minOf(0.96f, rawHeight * heightScale) else base
                output[off] = scaledHeight
                output[off + 1] = width
                // Store relative radius; pixel rounding occurs at draw time.
                output[off + 2] = width * 0.5f
                output[off + 3] = offsetX + i * pitch + slot * 0.5f
            }
        } else {
            // Exact ColorOS 72x72 6-bar horizontal layout driven by real-time levels.
            val scale = 1f / COLOROS_CANVAS
            val barW = COLOROS_BAR_W * scale
            val barMin = COLOROS_BAR_MIN * scale
            val span = (COLOROS_BAR_MAX - COLOROS_BAR_MIN) * scale
            for (i in 0 until 6) {
                val off = i * 4
                val v = if (playing) levels[i].coerceIn(0f, 1f) else 0f
                val h = if (playing) minOf(0.92f, barMin + v * span * heightScale) else barMin
                output[off] = h
                output[off + 1] = barW
                output[off + 2] = barW * 0.5f
                output[off + 3] = COLOROS_BAR_X[i] * scale
            }
        }
    }

    /** Pixel rounding matching Apple's integer corner radius for live iOS bars. */
    fun pixelRadius(normalizedRadius: Float, pixelSize: Float, iosLive: Boolean): Float {
        val raw = normalizedRadius * pixelSize
        return if (iosLive) maxOf(1f, round(raw)) else raw
    }
}
