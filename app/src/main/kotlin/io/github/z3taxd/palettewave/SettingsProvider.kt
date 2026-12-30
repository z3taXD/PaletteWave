package io.github.z3taxd.palettewave

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** Read-only settings bridge; SystemUI reads settings without granting write access to other apps. */
class SettingsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        require(WaveSettings.URI == uri) { "Unknown settings URI: $uri" }
        val ctx = checkNotNull(context)
        val s = WaveSettings.load(ctx)
        val cursor = MatrixCursor(
            arrayOf(
                WaveSettings.COL_ENABLED,
                WaveSettings.COL_STYLE,
                WaveSettings.COL_ALBUM_TINT,
                WaveSettings.COL_CAPTURE_MODE,
                WaveSettings.COL_HEIGHT_PERCENT,
                WaveSettings.COL_SENSITIVITY_PERCENT,
                WaveSettings.COL_FPS_CAP,
            ),
            1,
        )
        cursor.addRow(
            arrayOf<Any>(
                if (s.enabled) 1 else 0,
                s.style.value,
                if (s.albumTint) 1 else 0,
                s.captureMode.value,
                s.heightPercent,
                s.sensitivityPercent,
                s.fpsCap,
            ),
        )
        cursor.setNotificationUri(ctx.contentResolver, WaveSettings.URI)
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.palettewave.config"

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw SecurityException("Read-only provider")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Read-only provider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Read-only provider")
}
