package io.github.z3taxd.palettewave.module

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.widget.ImageView
import io.github.z3taxd.palettewave.WaveSettings
import io.github.z3taxd.palettewave.audio.AudioCaptureSession
import io.github.z3taxd.palettewave.ui.ArtworkProcessor
import io.github.z3taxd.palettewave.ui.WaveformRenderer
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Coordinates tracked Fluid Cloud voice-print Lottie views, live settings, media state,
 * a single shared [AudioCaptureSession], and paced [Choreographer] invalidations.
 */
internal class FluidCloudController(
    private val context: Context,
    private val logger: (Int, String, Throwable?) -> Unit,
) : Choreographer.FrameCallback {

    private class Slot(
        var lottieDrawable: Drawable?,
        var wasRunning: Boolean = false,
    )

    private val main = Handler(Looper.getMainLooper())
    private val renderer = WaveformRenderer()
    private val slots = WeakHashMap<ImageView, Slot>()

    @Volatile
    private var settings = WaveSettings.Snapshot()

    @Volatile
    private var disposed = false

    private var worker: ExecutorService? = null
    private var settingsObserver: ContentObserver? = null
    private var settingsReadQueued = false

    private var mediaTracker: MediaTracker? = null
    private var captureSession: AudioCaptureSession? = null
    private var captureUid = -1
    private var captureMode = WaveSettings.CaptureMode.AUTO
    private var captureGeneration = 0
    private var lastBackend: String? = null

    private var frameScheduled = false
    private var lastFrameNs = 0L

    private val delayedStopCapture = Runnable {
        if (!disposed && !shouldCapture()) {
            stopCaptureImmediate()
        }
    }

    fun start() {
        if (disposed) return
        ensureWorker()
        observeSettings()
        if (mediaTracker == null) {
            mediaTracker = MediaTracker(
                context = context,
                main = main,
                worker = { worker },
                log = { msg, err -> logger(Log.WARN, msg, err) },
                onStateChanged = { onMain { reconcileState() } },
                onArtworkReady = { processed ->
                    if (!disposed) {
                        renderer.setArtwork(processed)
                        invalidateAllVisible()
                    }
                },
            ).also { it.start() }
        }
    }

    fun onVoicePrintLoaded(view: ImageView, lottieDrawable: Drawable?, isVoicePrint: Boolean) {
        onMain {
            if (disposed) return@onMain
            if (isVoicePrint) {
                val existing = slots[view]
                if (existing == null) {
                    slots[view] = Slot(lottieDrawable)
                    logger(Log.INFO, "Tracked Fluid Cloud voice-print view (${slots.size} active)", null)
                } else {
                    existing.lottieDrawable = lottieDrawable
                }
                view.invalidate()
                reconcileState()
            } else {
                releaseSlot(view)
            }
        }
    }

    fun onRecycledForNonLottie(view: ImageView) {
        onMain {
            if (disposed) return@onMain
            releaseSlot(view)
        }
    }

    fun isTracked(view: ImageView): Boolean = slots.containsKey(view)

    /**
     * Called inside hooked `LottieDrawable.draw(Canvas)`. Returns true when PaletteWave painted
     * the frame and the stock Lottie draw should be skipped.
     */
    fun interceptDraw(
        view: ImageView,
        drawable: Drawable,
        canvas: Canvas,
        pauseLottie: (Drawable) -> Unit,
    ): Boolean {
        if (disposed || !settings.enabled) return false
        val slot = slots[view] ?: return false
        if (slot.lottieDrawable != null && slot.lottieDrawable !== drawable) return false
        if (view.drawable !== drawable) return false

        if (drawable is Animatable && drawable.isRunning) {
            slot.wasRunning = true
            pauseLottie(drawable)
        }

        val nowMs = SystemClock.uptimeMillis()
        renderer.draw(canvas, drawable, nowMs)
        reconcileState()
        return true
    }

    private fun releaseSlot(view: ImageView) {
        val removed = slots.remove(view) ?: return
        restoreStockAnimation(view, removed)
        if (slots.isEmpty()) {
            stopCaptureImmediate()
            stopFrames()
        }
    }

    private fun restoreStockAnimation(view: ImageView, slot: Slot) {
        val d = slot.lottieDrawable ?: view.drawable
        if (slot.wasRunning && d is Animatable && view.isAttachedToWindow && view.drawable === d) {
            try {
                d.start()
            } catch (_: Throwable) {
            }
        }
        view.invalidate()
    }

    private fun anySlotVisible(): Boolean {
        for (view in slots.keys) {
            if (isViewVisible(view)) return true
        }
        return false
    }

    private fun isViewVisible(view: ImageView): Boolean =
        view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE

    private fun shouldCapture(): Boolean {
        val mt = mediaTracker ?: return false
        return !disposed && settings.enabled && mt.isInteractive && mt.playing && anySlotVisible()
    }

    private fun reconcileState() {
        if (disposed) return
        val nowMs = SystemClock.uptimeMillis()
        val mt = mediaTracker
        val playing = mt?.playing == true
        renderer.updateSettings(settings, nowMs)
        renderer.setPlaying(playing, nowMs)

        if (!settings.enabled) {
            stopCaptureImmediate()
            stopFrames()
            for ((view, slot) in ArrayList(slots.entries)) {
                restoreStockAnimation(view, slot)
            }
            return
        }

        if (shouldCapture()) {
            main.removeCallbacks(delayedStopCapture)
            ensureCaptureStarted(mt!!.activeUid, settings.captureMode)
            scheduleFrame()
        } else {
            if (!playing || mt?.isInteractive == false) {
                main.removeCallbacks(delayedStopCapture)
                stopCaptureImmediate()
            } else if (captureSession != null) {
                // Brief grace period avoids audio glitching when the capsule momentarily hides during morphs.
                main.removeCallbacks(delayedStopCapture)
                main.postDelayed(delayedStopCapture, CAPTURE_RELEASE_GRACE_MS)
            }
            if (anySlotVisible() && renderer.needsMoreFrames(nowMs)) {
                scheduleFrame()
            } else if (mt?.isInteractive == false) {
                stopFrames()
            }
        }
    }

    private fun ensureCaptureStarted(uid: Int, mode: WaveSettings.CaptureMode) {
        if (captureSession != null && captureUid == uid && captureMode == mode) return
        stopCaptureImmediate()
        captureUid = uid
        captureMode = mode
        val token = ++captureGeneration
        val session = AudioCaptureSession(
            context = context,
            uid = uid,
            mode = mode,
            rangeDbProvider = { settings.visualizerRangeDb },
            pollIntervalMsProvider = { (1000L / settings.fpsCap.coerceIn(15, 120)).coerceIn(12L, 67L) },
            listener = object : AudioCaptureSession.Listener {
                override fun onBars(bars: FloatArray, backendName: String) {
                    main.post {
                        if (disposed || token != captureGeneration || !settings.enabled) return@post
                        if (lastBackend != backendName) {
                            lastBackend = backendName
                            logger(Log.INFO, "Spectrum live backend=$backendName uid=$uid", null)
                        }
                        val now = SystemClock.uptimeMillis()
                        if (renderer.setLiveBars(bars, now)) {
                            scheduleFrame()
                        }
                    }
                }

                override fun onUnavailable(reason: String) {
                    main.post {
                        if (disposed || token != captureGeneration) return@post
                        logger(Log.WARN, "Audio capture unavailable ($reason); using iOS fallback motion", null)
                        renderer.setUnavailable(SystemClock.uptimeMillis())
                        scheduleFrame()
                    }
                }
            },
        )
        captureSession = session
        session.start()
    }

    private fun stopCaptureImmediate() {
        captureGeneration++
        captureSession?.stop()
        captureSession = null
        captureUid = -1
        lastBackend = null
    }

    private fun scheduleFrame() {
        if (frameScheduled || disposed) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stopFrames() {
        if (!frameScheduled) return
        frameScheduled = false
        Choreographer.getInstance().removeFrameCallback(this)
        lastFrameNs = 0L
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        if (disposed || !settings.enabled) return
        val interactive = mediaTracker?.isInteractive ?: true
        if (!interactive || !anySlotVisible()) {
            lastFrameNs = 0L
            return
        }

        val frameIntervalNs = 1_000_000_000L / settings.fpsCap.coerceIn(15, 120)
        if (lastFrameNs != 0L && frameTimeNanos - lastFrameNs < frameIntervalNs - VSYNC_SLACK_NS) {
            scheduleFrame()
            return
        }
        lastFrameNs = frameTimeNanos

        val nowMs = SystemClock.uptimeMillis()
        renderer.evaluate(nowMs)
        invalidateAllVisible()

        if (renderer.needsMoreFrames(nowMs)) {
            val delayMs = ((frameIntervalNs - 2 * VSYNC_SLACK_NS) / 1_000_000L).coerceAtLeast(0L)
            frameScheduled = true
            if (delayMs > 0L) {
                Choreographer.getInstance().postFrameCallbackDelayed(this, delayMs)
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private fun invalidateAllVisible() {
        for (view in slots.keys) {
            if (isViewVisible(view)) {
                view.invalidate()
            }
        }
    }

    private fun observeSettings() {
        if (settingsObserver != null) return
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                readSettingsAsync()
            }
        }
        settingsObserver = observer
        try {
            context.contentResolver.registerContentObserver(WaveSettings.URI, false, observer)
            readSettingsAsync()
        } catch (t: RuntimeException) {
            settingsObserver = null
            logger(Log.WARN, "Cannot observe PaletteWave settings provider; using defaults", t)
        }
    }

    @Synchronized
    private fun readSettingsAsync() {
        if (disposed || settingsReadQueued) return
        settingsReadQueued = true
        ensureWorker().execute {
            synchronized(this) { settingsReadQueued = false }
            if (disposed) return@execute
            try {
                context.contentResolver.query(WaveSettings.URI, null, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@execute
                    val next = WaveSettings.Snapshot(
                        enabled = readInt(c, WaveSettings.COL_ENABLED, 1) != 0,
                        style = WaveSettings.Style.parse(readString(c, WaveSettings.COL_STYLE)),
                        albumTint = readInt(c, WaveSettings.COL_ALBUM_TINT, 1) != 0,
                        captureMode = WaveSettings.CaptureMode.parse(readString(c, WaveSettings.COL_CAPTURE_MODE)),
                        heightPercent = readInt(c, WaveSettings.COL_HEIGHT_PERCENT, WaveSettings.DEFAULT_HEIGHT_PERCENT),
                        sensitivityPercent = readInt(c, WaveSettings.COL_SENSITIVITY_PERCENT, WaveSettings.DEFAULT_SENSITIVITY_PERCENT),
                        fpsCap = readInt(c, WaveSettings.COL_FPS_CAP, WaveSettings.DEFAULT_FPS_CAP),
                    )
                    main.post {
                        if (disposed) return@post
                        settings = next
                        reconcileState()
                        invalidateAllVisible()
                        logger(
                            Log.INFO,
                            "Settings applied enabled=${next.enabled} style=${next.style.value} mode=${next.captureMode.value} height=${next.heightPercent}% fps=${next.fpsCap}",
                            null,
                        )
                    }
                }
            } catch (t: RuntimeException) {
                logger(Log.WARN, "Settings read failed; retaining previous values", t)
            }
        }
    }

    private fun readInt(c: android.database.Cursor, col: String, fallback: Int): Int {
        val idx = c.getColumnIndex(col)
        return if (idx >= 0) c.getInt(idx) else fallback
    }

    private fun readString(c: android.database.Cursor, col: String): String? {
        val idx = c.getColumnIndex(col)
        return if (idx >= 0) c.getString(idx) else null
    }

    @Synchronized
    private fun ensureWorker(): ExecutorService {
        return worker ?: Executors.newSingleThreadExecutor { r ->
            Thread(r, "PaletteWave-worker").apply { isDaemon = true }
        }.also { worker = it }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            main.post(action)
        }
    }

    fun shutdown(timeoutMs: Long): Boolean {
        disposed = true
        main.removeCallbacksAndMessages(null)
        stopCaptureImmediate()
        stopFrames()
        settingsObserver?.let {
            try {
                context.contentResolver.unregisterContentObserver(it)
            } catch (_: Throwable) {
            }
        }
        settingsObserver = null
        mediaTracker?.stop()
        mediaTracker = null
        for ((view, slot) in ArrayList(slots.entries)) {
            restoreStockAnimation(view, slot)
        }
        slots.clear()
        renderer.setArtwork(null)

        val exec = synchronized(this) { worker.also { worker = null } }
        exec?.shutdownNow()
        val captureStopped = AudioCaptureSession.stopAllAndAwait(timeoutMs)
        val workerStopped = exec?.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS) ?: true
        return captureStopped && workerStopped
    }

    private companion object {
        const val CAPTURE_RELEASE_GRACE_MS = 900L
        const val VSYNC_SLACK_NS = 3_500_000L
    }
}
