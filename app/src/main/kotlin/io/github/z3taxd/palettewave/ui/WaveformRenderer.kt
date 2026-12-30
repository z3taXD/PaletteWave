package io.github.z3taxd.palettewave.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.PathInterpolator
import io.github.z3taxd.palettewave.WaveSettings
import io.github.z3taxd.palettewave.WaveSettings.Style
import java.util.concurrent.ThreadLocalRandom

/**
 * Shared waveform state and Canvas renderer. Draws directly inside a hooked Fluid Cloud
 * LottieDrawable's bounds so every capsule clip, alpha fade, and morph animation is inherited natively.
 */
internal class WaveformRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val cornerBuilders = Array(6) { ContinuousCorners.Builder() }
    private val shaderMatrix = Matrix()

    private val motion = GeometryTransition(
        { t -> LIVE_CURVE.getInterpolation(t.toFloat()).toDouble() },
        { t -> PAUSE_CURVE.getInterpolation(t.toFloat()).toDouble() },
    )
    private val targetGeometry = FloatArray(GeometryTransition.COMPONENTS)
    private val liveValues = FloatArray(6)
    private val fallbackValues = FloatArray(6)
    private val silence = FloatArray(6)

    private var settings = WaveSettings.Snapshot()
    private var playing = false
    private var unavailable = false
    private var fallbackStartMs = 0L
    private var fallbackVariant = 0

    private var artworkShader: BitmapShader? = null
    private var artworkWidth = 0
    private var dominantColor = ArtworkProcessor.DEFAULT_COLOR
    private var gradientTop = Color.WHITE
    private var gradientBottom = Color.WHITE
    private var linearGradient: LinearGradient? = null
    private var initialized = false

    fun updateSettings(next: WaveSettings.Snapshot, nowMs: Long) {
        val changed = settings != next
        settings = next
        if (!changed && initialized) return
        evaluate(nowMs)
        computeTarget(targetGeometry)
        if (!initialized) {
            motion.reset(targetGeometry)
            initialized = true
        } else {
            motion.transition(targetGeometry, nowMs, GeometryTransition.LIVE_DURATION_MS)
        }
    }

    fun setPlaying(isPlaying: Boolean, nowMs: Long): Boolean {
        if (playing == isPlaying && initialized) return false
        evaluate(nowMs)
        playing = isPlaying
        if (!isPlaying) {
            liveValues.fill(0f)
            unavailable = false
        }
        computeTarget(targetGeometry)
        val duration = if (isPlaying) GeometryTransition.LIVE_DURATION_MS else GeometryTransition.PAUSE_DURATION_MS
        initialized = true
        return motion.transition(targetGeometry, nowMs, duration)
    }

    fun setLiveBars(bars: FloatArray, nowMs: Long): Boolean {
        evaluate(nowMs)
        unavailable = false
        bars.copyInto(liveValues, 0, 0, 6)
        computeTarget(targetGeometry)
        initialized = true
        return motion.transition(targetGeometry, nowMs, GeometryTransition.LIVE_DURATION_MS)
    }

    fun setUnavailable(nowMs: Long) {
        if (!unavailable) {
            fallbackStartMs = nowMs
            fallbackVariant = ThreadLocalRandom.current().nextInt(3)
            unavailable = true
        }
    }

    fun setArtwork(processed: ArtworkProcessor.ProcessedArtwork?) {
        if (processed == null) {
            artworkShader = null
            artworkWidth = 0
            dominantColor = ArtworkProcessor.DEFAULT_COLOR
            gradientTop = Color.WHITE
            gradientBottom = Color.WHITE
            linearGradient = null
            return
        }
        val bmp: Bitmap = processed.backdrop
        artworkShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        artworkWidth = bmp.width
        dominantColor = processed.dominantColor
        gradientTop = processed.gradientTop
        gradientBottom = processed.gradientBottom
        linearGradient = LinearGradient(
            0f,
            0f,
            0f,
            1f,
            gradientTop,
            gradientBottom,
            Shader.TileMode.CLAMP,
        )
    }

    fun evaluate(nowMs: Long) {
        if (!initialized) {
            computeTarget(targetGeometry)
            motion.reset(targetGeometry)
            initialized = true
        }
        if (playing && unavailable) {
            FallbackFrames.sample((nowMs - fallbackStartMs) / 2660.0, fallbackVariant, fallbackValues)
            WaveformGeometry.calculate(
                style = settings.style,
                levels = fallbackValues,
                fallback = true,
                playing = true,
                heightScale = settings.heightScale,
                output = targetGeometry,
            )
            motion.display(targetGeometry)
        } else {
            motion.evaluate(nowMs)
        }
    }

    fun needsMoreFrames(nowMs: Long): Boolean = (playing && unavailable) || motion.animating(nowMs)

    fun draw(canvas: Canvas, drawable: Drawable, nowMs: Long) {
        val bounds: Rect = drawable.bounds
        if (bounds.isEmpty) return
        evaluate(nowMs)

        val size = minOf(bounds.width(), bounds.height()).toFloat()
        if (size <= 0f) return
        val left = bounds.left + (bounds.width() - size) * 0.5f
        val centerY = bounds.exactCenterY()
        val drawableAlpha = drawable.alpha

        val style = settings.style
        val useArtShader = style == Style.IOS && artworkShader != null && artworkWidth > 0
        val useHybridGradient = style == Style.HYBRID && settings.albumTint && linearGradient != null
        val useColorTint = !useArtShader && !useHybridGradient && settings.albumTint

        paint.colorFilter = null
        when {
            useArtShader -> {
                val shader = artworkShader!!
                shaderMatrix.setScale(size / artworkWidth, size / artworkWidth)
                shaderMatrix.postTranslate(left, centerY - size * 0.5f)
                shader.setLocalMatrix(shaderMatrix)
                paint.shader = shader
                paint.color = Color.WHITE
                paint.alpha = drawableAlpha
            }
            useHybridGradient -> {
                paint.shader = linearGradient
                paint.color = Color.WHITE
                paint.alpha = drawableAlpha
            }
            useColorTint -> {
                paint.shader = null
                paint.color = dominantColor
                paint.alpha = (Color.alpha(dominantColor) * drawableAlpha + 127) / 255
            }
            else -> {
                paint.shader = null
                paint.color = Color.WHITE
                paint.alpha = (0xCC * drawableAlpha + 127) / 255
            }
        }

        val iosLive = style.usesIosGeometry && !(playing && unavailable)
        for (i in 0 until 6) {
            val off = i * 4
            val barH = minOf(size, motion.shown[off] * size)
            val barW = motion.shown[off + 1] * size
            if (barH <= 0f || barW <= 0f) continue
            val rad = WaveformGeometry.pixelRadius(motion.shown[off + 2], size, iosLive)
            val cx = left + motion.shown[off + 3] * size
            rect.set(cx - barW * 0.5f, centerY - barH * 0.5f, cx + barW * 0.5f, centerY + barH * 0.5f)

            if (useHybridGradient) {
                val grad = linearGradient!!
                shaderMatrix.setScale(1f, if (playing) barH else -barH)
                shaderMatrix.postTranslate(0f, if (playing) rect.top else rect.bottom)
                grad.setLocalMatrix(shaderMatrix)
            }

            if (style.usesIosGeometry) {
                canvas.drawPath(cornerBuilders[i].build(rect, rad), paint)
            } else {
                canvas.drawRoundRect(rect, rad, rad, paint)
            }
        }
        paint.shader = null
    }

    private fun computeTarget(out: FloatArray) {
        val levels = when {
            !playing -> silence
            unavailable -> fallbackValues
            else -> liveValues
        }
        WaveformGeometry.calculate(
            style = settings.style,
            levels = levels,
            fallback = unavailable,
            playing = playing,
            heightScale = settings.heightScale,
            output = out,
        )
    }

    private companion object {
        val LIVE_CURVE = PathInterpolator(0f, 0f, 0.58f, 1f)
        val PAUSE_CURVE = PathInterpolator(0.33f, 1f, 0.67f, 1f)
    }
}
