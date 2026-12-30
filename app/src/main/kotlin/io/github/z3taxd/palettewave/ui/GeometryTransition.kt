package io.github.z3taxd.palettewave.ui

import java.util.function.DoubleUnaryOperator

/** Interruptible 6-bar geometry interpolator (80 ms live ease-out, 900 ms pause collapse). */
internal class GeometryTransition(
    private val liveCurve: DoubleUnaryOperator,
    private val pauseCurve: DoubleUnaryOperator,
) {
    val shown = FloatArray(COMPONENTS)
    private val start = FloatArray(COMPONENTS)
    private val target = FloatArray(COMPONENTS)
    private var started = 0L
    private var duration = 0L
    private var direct = false

    fun reset(geometry: FloatArray) {
        geometry.copyInto(shown, 0, 0, COMPONENTS)
        geometry.copyInto(start, 0, 0, COMPONENTS)
        geometry.copyInto(target, 0, 0, COMPONENTS)
        direct = false
        duration = 0L
    }

    fun display(geometry: FloatArray) {
        geometry.copyInto(shown, 0, 0, COMPONENTS)
        direct = true
    }

    fun transition(geometry: FloatArray, now: Long, milliseconds: Long): Boolean {
        evaluate(now)
        if (!direct && !animating(now) && shown.contentEquals(geometry)) return false
        shown.copyInto(start, 0, 0, COMPONENTS)
        geometry.copyInto(target, 0, 0, COMPONENTS)
        started = now
        duration = milliseconds
        direct = false
        return true
    }

    fun evaluate(now: Long) {
        if (direct) return
        val fraction = if (duration == 0L) 1f
        else ((now - started) / duration.toFloat()).coerceIn(0f, 1f)
        val curve = if (duration == PAUSE_DURATION_MS) pauseCurve else liveCurve
        val eased = curve.applyAsDouble(fraction.toDouble()).toFloat()
        for (i in 0 until COMPONENTS) {
            shown[i] = start[i] + (target[i] - start[i]) * eased
        }
    }

    fun animating(now: Long): Boolean = !direct && now - started < duration

    companion object {
        const val COMPONENTS = 24
        const val LIVE_DURATION_MS = 80L
        const val PAUSE_DURATION_MS = 900L
    }
}
