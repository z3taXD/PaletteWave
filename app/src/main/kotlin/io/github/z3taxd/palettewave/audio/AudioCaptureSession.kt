package io.github.z3taxd.palettewave.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.Visualizer
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.z3taxd.palettewave.WaveSettings.CaptureMode
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Multi-tier real-time audio capture session:
 *
 * 1. Privileged 48 kHz mono Float32 AudioPolicy loopback (UID-isolated, HyperWave DSP).
 * 2. Privileged 48 kHz mono PCM_16BIT AudioPolicy loopback (works even without system_server hook).
 * 3. Unprivileged 48 kHz mono PCM_16BIT AudioPolicy loopback.
 * 4. Output-mix Visualizer(0) fallback (handles DRM/ALLOW_CAPTURE_BY_NONE apps in AUTO mode).
 *
 * Original playback routing is never altered (`ROUTE_FLAG_RENDER | ROUTE_FLAG_LOOP_BACK`).
 */
class AudioCaptureSession(
    private val context: Context,
    private val uid: Int,
    private val mode: CaptureMode,
    private val rangeDbProvider: () -> Float,
    private val pollIntervalMsProvider: () -> Long,
    private val listener: Listener,
) : Runnable {
    interface Listener {
        fun onBars(bars: FloatArray, backendName: String)
        fun onUnavailable(reason: String)
    }

    private val lifecycle = CaptureLifecycle<AudioRecord>(
        "PaletteWave-stop-$uid",
        stopRecord = { rec ->
            try {
                rec.stop()
            } catch (_: IllegalStateException) {
            }
        },
        releaseRecord = { it.release() },
    )

    @Volatile
    private var visualizerStopped = false
    private val stopped: Boolean get() = lifecycle.isStopped || visualizerStopped
    private val thread = Thread(this, "PaletteWave-cap-$uid")

    fun start() {
        active.add(this)
        try {
            thread.start()
        } catch (t: Throwable) {
            active.remove(this)
            throw t
        }
    }

    fun stop() {
        visualizerStopped = true
        lifecycle.stop()
        thread.interrupt()
    }

    override fun run() {
        try {
            runSession()
        } finally {
            try {
                lifecycle.awaitStopped()?.let { err ->
                    Log.e(TAG, "Cannot stop audio record", err)
                }
            } finally {
                active.remove(this)
            }
        }
    }

    private fun runSession() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        if (mode == CaptureMode.VISUALIZER || uid < 0) {
            runVisualizerFallback("mode=$mode uid=$uid")
            return
        }

        val manager = context.getSystemService(AudioManager::class.java)
        if (manager == null) {
            if (mode == CaptureMode.AUTO) {
                runVisualizerFallback("AudioManager unavailable")
            } else {
                notifyUnavailable("AudioManager unavailable")
            }
            return
        }

        val attempts = listOf(
            PcmTier(privileged = true, float32 = true, label = "pcm-f32-priv"),
            PcmTier(privileged = true, float32 = false, label = "pcm-i16-priv"),
            PcmTier(privileged = false, float32 = false, label = "pcm-i16-std"),
        )

        var lastError: Throwable? = null
        var switchToVisualizer = false

        for (tier in attempts) {
            if (stopped) return
            try {
                val outcome = runPcmAttempt(manager, tier)
                when (outcome) {
                    PcmOutcome.STOPPED -> return
                    PcmOutcome.SILENT_POLICY_BLOCKED -> {
                        if (mode == CaptureMode.AUTO) {
                            Log.w(TAG, "PCM loopback silent for uid=$uid on ${tier.label}; switching to Visualizer")
                            switchToVisualizer = true
                            break
                        }
                        return
                    }
                }
            } catch (t: Throwable) {
                val cause = unwrap(t)
                lastError = cause
                if (stopped) return
                Log.w(TAG, "Capture tier ${tier.label} failed uid=$uid: ${cause.javaClass.simpleName}: ${cause.message}")
            }
        }

        if (stopped) return
        if (switchToVisualizer || mode == CaptureMode.AUTO) {
            runVisualizerFallback(
                if (switchToVisualizer) "pcm-silent-drm" else (lastError?.message ?: "pcm-unavailable"),
            )
        } else {
            notifyUnavailable(
                lastError?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "PCM loopback unavailable",
            )
        }
    }

    private enum class PcmOutcome { STOPPED, SILENT_POLICY_BLOCKED }

    private data class PcmTier(val privileged: Boolean, val float32: Boolean, val label: String)

    private fun runPcmAttempt(manager: AudioManager, tier: PcmTier): PcmOutcome {
        if (stopped) return PcmOutcome.STOPPED
        var policy: Any? = null
        lateinit var policyClass: Class<*>
        var registered = false
        try {
            val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
            val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
            val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()
            ruleBuilderClass.getMethod("setTargetMixRole", Int::class.java).invoke(ruleBuilder, 0)
            // RULE_MATCH_UID = 4
            ruleBuilderClass.getMethod("addMixRule", Int::class.java, Any::class.java).invoke(ruleBuilder, 4, uid)
            val attrsBuilder = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            if (tier.privileged && tier.float32) {
                AudioAttributes.Builder::class.java
                    .getMethod("addTag", String::class.java)
                    .invoke(attrsBuilder, RULE_TAG)
            }
            // RULE_MATCH_ATTRIBUTE_USAGE = 1
            ruleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.java)
                .invoke(ruleBuilder, attrsBuilder.build(), 1)
            ruleBuilderClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.java)
                .invoke(ruleBuilder, tier.privileged)
            val rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

            val encoding = if (tier.float32) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
            val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
            val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
            val mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
            val format = AudioFormat.Builder()
                .setSampleRate(AppleDspAnalyzer.SAMPLE_RATE)
                .setEncoding(encoding)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
            // ROUTE_FLAG_RENDER (1) | ROUTE_FLAG_LOOP_BACK (2) = 3
            mixBuilderClass.getMethod("setRouteFlags", Int::class.java).invoke(mixBuilder, 3)
            val mix = mixBuilderClass.getMethod("build").invoke(mixBuilder)

            policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
            val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
            val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(context)
            policyBuilderClass.getMethod("setLooper", Looper::class.java).invoke(policyBuilder, Looper.getMainLooper())
            policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
            policy = policyBuilderClass.getMethod("build").invoke(policyBuilder)
            if (stopped) return PcmOutcome.STOPPED

            val status = AudioManager::class.java
                .getMethod("registerAudioPolicy", policyClass)
                .invoke(manager, policy) as Int
            if (status != 0) throw IllegalStateException("registerAudioPolicy=$status")
            registered = true

            val recorder = policyClass.getMethod("createAudioRecordSink", mixClass)
                .invoke(policy, mix) as AudioRecord?
                ?: throw IllegalStateException("createAudioRecordSink returned null")

            val started = lifecycle.start(recorder) { rec ->
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord state=${rec.state}")
                }
                if (rec.sampleRate != AppleDspAnalyzer.SAMPLE_RATE ||
                    rec.channelCount != 1 ||
                    rec.audioFormat != encoding
                ) {
                    throw IllegalStateException(
                        "Unexpected format sr=${rec.sampleRate} ch=${rec.channelCount} enc=${rec.audioFormat}",
                    )
                }
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("AudioRecord did not enter RECORDSTATE_RECORDING")
                }
            }
            if (!started) return PcmOutcome.STOPPED

            Log.i(TAG, "Capture started uid=$uid tier=${tier.label} 48000Hz mono")
            val dsp = AppleDspAnalyzer()
            val floatBuf = FloatArray(AppleDspAnalyzer.FRAMES)
            val shortBuf = if (tier.float32) null else ShortArray(AppleDspAnalyzer.FRAMES)
            var zeroStreak = 0
            var everHeardAudio = false

            while (!stopped) {
                val readOk = if (tier.float32) {
                    readExactFloats(recorder, floatBuf)
                } else {
                    readExactShorts(recorder, shortBuf!!, floatBuf)
                }
                if (!readOk || stopped) break

                var peak = 0f
                for (i in 0 until AppleDspAnalyzer.WINDOW) {
                    val a = abs(floatBuf[i])
                    if (a > peak) peak = a
                }
                if (peak > 1e-6f) {
                    everHeardAudio = true
                    zeroStreak = 0
                } else {
                    zeroStreak++
                    // If an app declares ALLOW_CAPTURE_BY_NONE, loopback yields pure digital zero
                    // from block 1 onward. Switch to Visualizer after ~2 seconds of initial digital zero.
                    if (mode == CaptureMode.AUTO && !everHeardAudio && zeroStreak >= SILENT_FALLBACK_BLOCKS) {
                        return PcmOutcome.SILENT_POLICY_BLOCKED
                    }
                }

                // Allocate a fresh 6-float snapshot per block so posted UI updates cannot race.
                val bars = dsp.analyze(floatBuf, FloatArray(AppleDspAnalyzer.BANDS))
                listener.onBars(bars, tier.label)
            }
            return PcmOutcome.STOPPED
        } finally {
            try {
                lifecycle.release()
            } catch (e: RuntimeException) {
                Log.e(TAG, "Cannot release AudioRecord", e)
            }
            if (registered) {
                try {
                    AudioManager::class.java
                        .getMethod("unregisterAudioPolicy", policyClass)
                        .invoke(manager, policy)
                } catch (e: ReflectiveOperationException) {
                    Log.e(TAG, "Cannot unregister AudioPolicy", e)
                }
            }
        }
    }

    private fun readExactFloats(recorder: AudioRecord, dst: FloatArray): Boolean {
        var offset = 0
        while (offset < dst.size && !stopped) {
            val n = recorder.read(dst, offset, dst.size - offset, AudioRecord.READ_BLOCKING)
            if (n <= 0) return false
            offset += n
        }
        return offset == dst.size
    }

    private fun readExactShorts(recorder: AudioRecord, tmp: ShortArray, dst: FloatArray): Boolean {
        var offset = 0
        while (offset < tmp.size && !stopped) {
            val n = recorder.read(tmp, offset, tmp.size - offset, AudioRecord.READ_BLOCKING)
            if (n <= 0) return false
            offset += n
        }
        if (offset != tmp.size) return false
        val inv = 1f / 32768f
        for (i in dst.indices) {
            dst[i] = tmp[i] * inv
        }
        return true
    }

    private fun runVisualizerFallback(reason: String) {
        if (stopped) return
        var vis: Visualizer? = null
        try {
            vis = Visualizer(0)
            vis.enabled = false
            val range = Visualizer.getCaptureSizeRange()
            val size = minOf(1024, range[1]).coerceAtLeast(range[0])
            vis.captureSize = size
            vis.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            val sampleRateHz = (vis.samplingRate / 1000).coerceAtLeast(8_000)
            vis.enabled = true

            Log.i(TAG, "Visualizer(0) started reason=$reason size=$size fs=$sampleRateHz")
            val analyzer = VisualizerDspAnalyzer(size, sampleRateHz)
            val wave = ByteArray(size)
            var lastMs = 0L

            while (!stopped) {
                val now = SystemClock.uptimeMillis()
                val dt = if (lastMs == 0L) 0.033f else ((now - lastMs) / 1000f).coerceIn(0.005f, 0.25f)
                lastMs = now
                if (vis.getWaveForm(wave) == Visualizer.SUCCESS) {
                    val bars = analyzer.analyze(wave, dt, rangeDbProvider(), FloatArray(AppleDspAnalyzer.BANDS))
                    listener.onBars(bars, "visualizer-0")
                }
                val sleepMs = pollIntervalMsProvider().coerceIn(12L, 80L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    if (stopped) break
                }
            }
        } catch (t: Throwable) {
            if (!stopped) {
                val cause = unwrap(t)
                Log.e(TAG, "Visualizer(0) unavailable", cause)
                notifyUnavailable("${cause.javaClass.simpleName}: ${cause.message}")
            }
        } finally {
            if (vis != null) {
                try {
                    vis.enabled = false
                } catch (_: Throwable) {
                }
                try {
                    vis.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun notifyUnavailable(reason: String) {
        if (!stopped) listener.onUnavailable(reason)
    }

    private fun unwrap(t: Throwable): Throwable =
        if (t is InvocationTargetException && t.cause != null) t.cause!! else t

    companion object {
        const val RULE_TAG = "io.github.z3taxd.palettewave.capture.48k.v1"
        private const val TAG = "PaletteWave"
        private const val SILENT_FALLBACK_BLOCKS = 24 // ~2.05 s at 4096 frames / 48 kHz
        private val active = ConcurrentHashMap.newKeySet<AudioCaptureSession>()

        internal fun stopAllAndAwait(timeoutMs: Long): Boolean {
            val sessions = active.toList()
            sessions.forEach { it.stop() }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            for (session in sessions) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return false
                TimeUnit.NANOSECONDS.timedJoin(session.thread, remaining)
                if (session.thread.isAlive) return false
            }
            return active.isEmpty()
        }
    }
}
