package io.github.z3taxd.palettewave

import android.content.Context
import android.net.Uri

/** Device-protected settings shared live between the app UI and SystemUI hooks. */
object WaveSettings {
    const val AUTHORITY = "io.github.z3taxd.palettewave.settings"
    val URI: Uri = Uri.parse("content://$AUTHORITY/config")

    const val COL_ENABLED = "enabled"
    const val COL_STYLE = "style"
    const val COL_ALBUM_TINT = "album_tint"
    const val COL_CAPTURE_MODE = "capture_mode"
    const val COL_HEIGHT_PERCENT = "height_percent"
    const val COL_SENSITIVITY_PERCENT = "sensitivity_percent"
    const val COL_FPS_CAP = "fps_cap"

    const val DEFAULT_ENABLED = true
    const val DEFAULT_ALBUM_TINT = true
    const val MIN_HEIGHT_PERCENT = 50
    const val MAX_HEIGHT_PERCENT = 200
    const val DEFAULT_HEIGHT_PERCENT = 140
    const val MIN_SENSITIVITY_PERCENT = 20
    const val MAX_SENSITIVITY_PERCENT = 200
    const val DEFAULT_SENSITIVITY_PERCENT = 100
    const val MIN_FPS_CAP = 15
    const val MAX_FPS_CAP = 120
    const val DEFAULT_FPS_CAP = 60

    private const val PREF_FILE = "palettewave_settings"

    enum class Style(val value: String) {
        IOS("ios"),
        HYBRID("hybrid"),
        COLOROS("coloros");

        val usesIosGeometry: Boolean get() = this != COLOROS

        companion object {
            fun parse(raw: String?): Style = entries.firstOrNull { it.value == raw } ?: IOS
        }
    }

    enum class CaptureMode(val value: String) {
        AUTO("auto"),
        PCM_LOOPBACK("pcm"),
        VISUALIZER("visualizer");

        companion object {
            fun parse(raw: String?): CaptureMode = entries.firstOrNull { it.value == raw } ?: AUTO
        }
    }

    data class Snapshot(
        val enabled: Boolean = DEFAULT_ENABLED,
        val style: Style = Style.IOS,
        val albumTint: Boolean = DEFAULT_ALBUM_TINT,
        val captureMode: CaptureMode = CaptureMode.AUTO,
        val heightPercent: Int = DEFAULT_HEIGHT_PERCENT,
        val sensitivityPercent: Int = DEFAULT_SENSITIVITY_PERCENT,
        val fpsCap: Int = DEFAULT_FPS_CAP,
    ) {
        val heightScale: Float get() = heightPercent / 100f

        /** Maps sensitivity (20..200%) to Visualizer dynamic range in dB (32 dB..12 dB). */
        val visualizerRangeDb: Float
            get() {
                val t = ((sensitivityPercent - MIN_SENSITIVITY_PERCENT).toFloat() /
                    (MAX_SENSITIVITY_PERCENT - MIN_SENSITIVITY_PERCENT)).coerceIn(0f, 1f)
                return 32f - t * 20f
            }
    }

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    fun load(context: Context): Snapshot {
        val p = prefs(context)
        return Snapshot(
            enabled = p.getBoolean(COL_ENABLED, DEFAULT_ENABLED),
            style = Style.parse(p.getString(COL_STYLE, Style.IOS.value)),
            albumTint = p.getBoolean(COL_ALBUM_TINT, DEFAULT_ALBUM_TINT),
            captureMode = CaptureMode.parse(p.getString(COL_CAPTURE_MODE, CaptureMode.AUTO.value)),
            heightPercent = p.getInt(COL_HEIGHT_PERCENT, DEFAULT_HEIGHT_PERCENT)
                .coerceIn(MIN_HEIGHT_PERCENT, MAX_HEIGHT_PERCENT),
            sensitivityPercent = p.getInt(COL_SENSITIVITY_PERCENT, DEFAULT_SENSITIVITY_PERCENT)
                .coerceIn(MIN_SENSITIVITY_PERCENT, MAX_SENSITIVITY_PERCENT),
            fpsCap = p.getInt(COL_FPS_CAP, DEFAULT_FPS_CAP)
                .coerceIn(MIN_FPS_CAP, MAX_FPS_CAP),
        )
    }

    fun update(context: Context, mutate: (Snapshot) -> Snapshot): Snapshot {
        val next = mutate(load(context))
        prefs(context).edit()
            .putBoolean(COL_ENABLED, next.enabled)
            .putString(COL_STYLE, next.style.value)
            .putBoolean(COL_ALBUM_TINT, next.albumTint)
            .putString(COL_CAPTURE_MODE, next.captureMode.value)
            .putInt(COL_HEIGHT_PERCENT, next.heightPercent.coerceIn(MIN_HEIGHT_PERCENT, MAX_HEIGHT_PERCENT))
            .putInt(COL_SENSITIVITY_PERCENT, next.sensitivityPercent.coerceIn(MIN_SENSITIVITY_PERCENT, MAX_SENSITIVITY_PERCENT))
            .putInt(COL_FPS_CAP, next.fpsCap.coerceIn(MIN_FPS_CAP, MAX_FPS_CAP))
            .apply()
        context.contentResolver.notifyChange(URI, null)
        return next
    }
}
