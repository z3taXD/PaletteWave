package io.github.z3taxd.palettewave.module

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.os.Binder
import android.os.Process
import android.util.Log
import io.github.z3taxd.palettewave.audio.AppleDspAnalyzer
import io.github.z3taxd.palettewave.audio.AudioCaptureSession
import io.github.libxposed.api.XposedInterface

/**
 * Thread-scoped format relaxation enabling privileged 48 kHz mono Float32 playback loopback ONLY
 * for PaletteWave's tagged, single-UID, USAGE_MEDIA, RENDER|LOOP_BACK audio policy from SystemUI.
 *
 * Original permission and projection checks inside AudioService remain completely untouched.
 * If this hook is unavailable (e.g. `system` scope unchecked), AudioCaptureSession automatically
 * falls back to stock-allowed 48 kHz PCM_16BIT loopback and Visualizer(0).
 */
internal class FullRateCaptureHooks(
    private val module: XposedInterface,
    private val hooks: ReloadableHooks,
    private val systemServer: Boolean,
) {
    private val scope = CaptureFormatScope()
    private var reportedInspectionFailure = false

    @Volatile
    private var systemUiUid = -1

    @SuppressLint("BlockedPrivateApi")
    fun install(loader: ClassLoader) {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix", false, loader)
        val builderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder", false, loader)
        val validate = mixClass.getDeclaredMethod("canBeUsedForPrivilegedMediaCapture", AudioFormat::class.java)
        hooks.install(validate, "capture.validate") { chain ->
            if (scope.allows(chain.getArg(0))) null else chain.proceed()
        }

        val build = builderClass.getDeclaredMethod("build")
        hooks.install(build, "capture.build") { chain ->
            val format = inspect {
                if (!trustedCaller()) return@inspect null
                val builder = chain.thisObject ?: return@inspect null
                eligibleFormat(
                    Reflect.field(builder, "mRule"),
                    Reflect.field(builder, "mRouteFlags") as? Int,
                    Reflect.field(builder, "mFormat") as? AudioFormat,
                )
            }
            if (format == null) chain.proceed() else scope.withFormat(format) { chain.proceed() }
        }
        module.deoptimize(build)

        if (systemServer) {
            val service = Class.forName("com.android.server.audio.AudioService", false, loader)
            val allowed = service.declaredMethods.firstOrNull { it.name == "isPolicyRegisterAllowed" }
                ?: return
            hooks.install(allowed, "capture.policy") { chain ->
                val format = inspect {
                    if (!trustedCaller()) return@inspect null
                    val config = chain.getArg(0) ?: return@inspect null
                    val mixes = Reflect.call(config, "getMixes") as? List<*> ?: return@inspect null
                    if (mixes.size != 1) return@inspect null
                    val mix = mixes.single() ?: return@inspect null
                    eligibleFormat(
                        Reflect.call(mix, "getRule"),
                        Reflect.call(mix, "getRouteFlags") as? Int,
                        Reflect.call(mix, "getFormat") as? AudioFormat,
                    )
                }
                if (format == null) chain.proceed() else scope.withFormat(format) { chain.proceed() }
            }
            module.deoptimize(allowed)
        }
        module.log(Log.INFO, TAG, "48kHz Float32 capture hooks installed systemServer=$systemServer")
    }

    private fun trustedCaller(): Boolean {
        if (!systemServer) return Binder.getCallingUid() == Process.myUid()
        val caller = Binder.getCallingUid()
        if (caller == Process.myUid()) return false
        if (systemUiUid >= 0) return caller == systemUiUid
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("currentActivityThread").invoke(null) ?: return false
        val context = activityThread.getMethod("getSystemContext").invoke(thread) as Context
        val uid = context.packageManager.getApplicationInfo(SYSTEM_UI, 0).uid
        systemUiUid = uid
        return caller == uid
    }

    private fun eligibleFormat(rule: Any?, routes: Int?, format: AudioFormat?): AudioFormat? {
        if (rule == null || routes != 3 || format == null) return null
        if (format.sampleRate != AppleDspAnalyzer.SAMPLE_RATE ||
            format.encoding != AudioFormat.ENCODING_PCM_FLOAT ||
            format.channelMask != AudioFormat.CHANNEL_OUT_MONO
        ) return null
        if (Reflect.call(rule, "getTargetMixRole") != 0 ||
            Reflect.call(rule, "allowPrivilegedMediaPlaybackCapture") != true ||
            Reflect.call(rule, "voiceCommunicationCaptureAllowed") != false
        ) return null
        val criteria = Reflect.call(rule, "getCriteria") as? List<*> ?: return null
        if (criteria.size != 2) return null
        var uid = -1
        var markedMedia = false
        for (criterion in criteria) {
            if (criterion == null) return null
            when (Reflect.call(criterion, "getRule")) {
                4 -> uid = Reflect.call(criterion, "getIntProp") as Int
                1 -> {
                    val attributes = Reflect.call(criterion, "getAudioAttributes") as? AudioAttributes
                        ?: return null
                    val tags = Reflect.call(attributes, "getTags") as? Set<*> ?: return null
                    markedMedia = attributes.usage == AudioAttributes.USAGE_MEDIA &&
                        tags == setOf(AudioCaptureSession.RULE_TAG)
                }
                else -> return null
            }
        }
        return if (uid >= 10000 && markedMedia) format else null
    }

    private fun inspect(action: () -> AudioFormat?): AudioFormat? = try {
        action()
    } catch (error: ReflectiveOperationException) {
        reportInspectionFailure(error)
        null
    } catch (error: RuntimeException) {
        reportInspectionFailure(error)
        null
    }

    private fun reportInspectionFailure(error: Exception) {
        if (reportedInspectionFailure) return
        reportedInspectionFailure = true
        module.log(Log.ERROR, TAG, "Cannot verify tagged capture; keeping stock format checks", error)
    }

    private companion object {
        const val TAG = "PaletteWave"
        const val SYSTEM_UI = "com.android.systemui"
    }
}

internal class CaptureFormatScope {
    private val current = ThreadLocal<Any>()

    fun allows(format: Any?): Boolean = format != null && current.get() === format

    fun <T> withFormat(format: Any, action: () -> T): T {
        val previous = current.get()
        current.set(format)
        try {
            return action()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }
}
