package io.github.z3taxd.palettewave.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin album artwork processor (runs once per track change on a background thread):
 *
 * 1. Produces the iOS-style HSP brightness-adjusted, saturation-boosted, 3-pass Gaussian-approximated
 *    blurred 96x96 backdrop used as a [android.graphics.BitmapShader] across the six waveform bars.
 * 2. Extracts a vibrant dominant color + harmonious vertical gradient pair legible on black capsules.
 */
object ArtworkProcessor {
    const val BACKDROP_SIZE = 96
    private const val BLUR_RADIUS = 24
    const val DEFAULT_COLOR = 0xD9FFFFFF.toInt()

    data class ProcessedArtwork(
        val backdrop: Bitmap,
        val dominantColor: Int,
        val gradientTop: Int,
        val gradientBottom: Int,
    )

    fun process(source: Bitmap?): ProcessedArtwork? {
        if (source == null || source.isRecycled) return null
        val readable = try {
            if (source.config == Bitmap.Config.HARDWARE) {
                source.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                source
            }
        } catch (_: RuntimeException) {
            return null
        } ?: return null

        val ownedReadable = readable !== source
        try {
            val backdrop = buildBackdrop(readable)
            val dominant = extractDominantColor(readable)
            val (top, bottom) = buildGradientPair(dominant)
            return ProcessedArtwork(backdrop, dominant, top, bottom)
        } catch (_: RuntimeException) {
            return null
        } finally {
            if (ownedReadable) readable.recycle()
        }
    }

    private fun buildBackdrop(source: Bitmap): Bitmap {
        val side = min(source.width, source.height).coerceAtLeast(1)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2

        // Downscale cropped square to 96x96 first so HSP brightness + blur are fast (~1.5 ms).
        val cropped = Bitmap.createBitmap(BACKDROP_SIZE, BACKDROP_SIZE, Bitmap.Config.ARGB_8888)
        val preCanvas = Canvas(cropped)
        val prePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        preCanvas.drawBitmap(
            source,
            Rect(left, top, left + side, top + side),
            Rect(0, 0, BACKDROP_SIZE, BACKDROP_SIZE),
            prePaint,
        )

        val pixels = IntArray(BACKDROP_SIZE * BACKDROP_SIZE)
        cropped.getPixels(pixels, 0, BACKDROP_SIZE, 0, 0, BACKDROP_SIZE, BACKDROP_SIZE)
        val brightness = computeHspBrightness(pixels)

        // Exact HyperWave/iOS adaptive contrast treatment so dark covers remain glowing on black island.
        val lightening = max(0.0, 0.6 - brightness).toFloat()
        val darkening = max(0.0, brightness - 0.7).toFloat()
        val satMatrix = ColorMatrix().apply {
            setSaturation(1.25f + 4f * lightening)
        }

        val styled = Bitmap.createBitmap(BACKDROP_SIZE, BACKDROP_SIZE, Bitmap.Config.ARGB_8888)
        val styledCanvas = Canvas(styled)
        val styledPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        styledCanvas.drawBitmap(cropped, 0f, 0f, styledPaint)
        cropped.recycle()

        if (darkening > 0f) {
            styledCanvas.drawColor(Color.argb((255f * darkening).roundToInt().coerceIn(0, 255), 0, 0, 0))
        }
        if (lightening > 0f) {
            styledCanvas.drawColor(Color.argb((255f * lightening).roundToInt().coerceIn(0, 255), 255, 255, 255))
        }

        styled.getPixels(pixels, 0, BACKDROP_SIZE, 0, 0, BACKDROP_SIZE, BACKDROP_SIZE)
        styled.recycle()

        val scratch = IntArray(pixels.size)
        blurInPlace(pixels, scratch, BACKDROP_SIZE, BLUR_RADIUS)

        return Bitmap.createBitmap(BACKDROP_SIZE, BACKDROP_SIZE, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, BACKDROP_SIZE, 0, 0, BACKDROP_SIZE, BACKDROP_SIZE)
        }
    }

    internal fun computeHspBrightness(argb: IntArray): Double {
        if (argb.isEmpty()) return 0.5
        var sum = 0.0
        for (color in argb) {
            val r = ((color ushr 16) and 0xFF) / 255.0
            val g = ((color ushr 8) and 0xFF) / 255.0
            val b = (color and 0xFF) / 255.0
            sum += sqrt(0.299 * r * r + 0.587 * g * g + 0.114 * b * b)
        }
        return sum / argb.size
    }

    /** Three separable sliding-window box passes (approximates Gaussian blur with edge clamping). */
    internal fun blurInPlace(pixels: IntArray, scratch: IntArray, size: Int, radius: Int) {
        val r = radius.coerceIn(1, size)
        for (pass in 0 until 3) {
            boxFilter(pixels, scratch, size, r, vertical = false)
            boxFilter(scratch, pixels, size, r, vertical = true)
        }
    }

    private fun boxFilter(src: IntArray, dst: IntArray, size: Int, radius: Int, vertical: Boolean) {
        val count = 2 * radius + 1
        val stride = if (vertical) size else 1
        for (line in 0 until size) {
            val base = if (vertical) line else line * size
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (pos in 0..2 * radius) {
                val idx = (pos - radius).coerceIn(0, size - 1)
                val c = src[base + idx * stride]
                sumA += (c ushr 24) and 0xFF
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (pos in 0 until size) {
                dst[base + pos * stride] =
                    ((sumA / count) shl 24) or ((sumR / count) shl 16) or ((sumG / count) shl 8) or (sumB / count)
                val removeIdx = (pos - radius).coerceAtLeast(0)
                val addIdx = (pos + radius + 1).coerceAtMost(size - 1)
                val oldC = src[base + removeIdx * stride]
                val newC = src[base + addIdx * stride]
                sumA += ((newC ushr 24) and 0xFF) - ((oldC ushr 24) and 0xFF)
                sumR += ((newC ushr 16) and 0xFF) - ((oldC ushr 16) and 0xFF)
                sumG += ((newC ushr 8) and 0xFF) - ((oldC ushr 8) and 0xFF)
                sumB += (newC and 0xFF) - (oldC and 0xFF)
            }
        }
    }

    internal fun extractDominantColor(source: Bitmap): Int {
        val sampleSize = 48
        val scaled = Bitmap.createScaledBitmap(source, sampleSize, sampleSize, true)
        val px = IntArray(sampleSize * sampleSize)
        scaled.getPixels(px, 0, sampleSize, 0, 0, sampleSize, sampleSize)
        if (scaled !== source) scaled.recycle()

        val weights = FloatArray(36)
        val sumR = DoubleArray(36)
        val sumG = DoubleArray(36)
        val sumB = DoubleArray(36)
        val hsv = FloatArray(3)
        var grayR = 0.0
        var grayG = 0.0
        var grayB = 0.0
        var grayCount = 0

        for (c in px) {
            if (Color.alpha(c) < 128) continue
            Color.colorToHSV(c, hsv)
            if (hsv[2] < 0.15f) continue
            if (hsv[1] < 0.22f) {
                grayR += Color.red(c)
                grayG += Color.green(c)
                grayB += Color.blue(c)
                grayCount++
                continue
            }
            val bin = min(35, (hsv[0] / 10f).toInt())
            val w = hsv[1] * hsv[1] * hsv[2]
            weights[bin] += w
            sumR[bin] += Color.red(c) * w
            sumG[bin] += Color.green(c) * w
            sumB[bin] += Color.blue(c) * w
        }

        var bestBin = -1
        var bestWeight = 0f
        var totalWeight = 0f
        for (k in 0 until 36) {
            totalWeight += weights[k]
            val smooth = weights[k] + 0.5f * (weights[(k + 35) % 36] + weights[(k + 1) % 36])
            if (smooth > bestWeight) {
                bestWeight = smooth
                bestBin = k
            }
        }

        if (bestBin < 0 || totalWeight < px.size * 0.02f) {
            val base = if (grayCount > 0) {
                Color.rgb((grayR / grayCount).toInt(), (grayG / grayCount).toInt(), (grayB / grayCount).toInt())
            } else {
                Color.WHITE
            }
            Color.colorToHSV(base, hsv)
            hsv[2] = max(hsv[2], 0.90f)
            return Color.HSVToColor(0xEB, hsv)
        }

        val chosen = Color.rgb(
            (sumR[bestBin] / weights[bestBin]).toInt(),
            (sumG[bestBin] / weights[bestBin]).toInt(),
            (sumB[bestBin] / weights[bestBin]).toInt(),
        )
        Color.colorToHSV(chosen, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 1.0f)
        hsv[2] = max(hsv[2], 0.88f)
        return Color.HSVToColor(0xF5, hsv)
    }

    internal fun buildGradientPair(dominant: Int): Pair<Int, Int> {
        val hsvTop = FloatArray(3)
        Color.colorToHSV(dominant, hsvTop)
        val hsvBottom = hsvTop.copyOf()
        // Slight hue & luminance lift at top, richer saturation at bottom for subtle 3D depth.
        hsvTop[0] = (hsvTop[0] + 12f) % 360f
        hsvTop[1] = (hsvTop[1] * 0.78f).coerceIn(0.25f, 1f)
        hsvTop[2] = min(1f, hsvTop[2] + 0.10f)

        hsvBottom[0] = (hsvBottom[0] + 348f) % 360f
        hsvBottom[1] = min(1f, hsvBottom[1] * 1.10f)
        hsvBottom[2] = max(0.68f, hsvBottom[2] * 0.84f)
        return Pair(Color.HSVToColor(0xFA, hsvTop), Color.HSVToColor(0xEB, hsvBottom))
    }
}
