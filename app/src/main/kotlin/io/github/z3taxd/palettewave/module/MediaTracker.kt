package io.github.z3taxd.palettewave.module

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.PowerManager
import android.os.Process
import io.github.z3taxd.palettewave.ui.ArtworkProcessor
import java.util.concurrent.ExecutorService

/**
 * Tracks active media playback (playing state, player UID, album artwork) and screen interactivity
 * inside SystemUI (which already holds MEDIA_CONTENT_CONTROL).
 */
internal class MediaTracker(
    private val context: Context,
    private val main: Handler,
    private val worker: () -> ExecutorService?,
    private val log: (String, Throwable?) -> Unit,
    private val onStateChanged: () -> Unit,
    private val onArtworkReady: (ArtworkProcessor.ProcessedArtwork?) -> Unit,
) : MediaSessionManager.OnActiveSessionsChangedListener {

    private val controllers = ArrayList<MediaController>()
    private val pm = context.getSystemService(PowerManager::class.java)
    private var sessionManager: MediaSessionManager? = null
    private var started = false

    @Volatile
    var playing: Boolean = false
        private set

    @Volatile
    var activePackage: String? = null
        private set

    @Volatile
    var activeUid: Int = -1
        private set

    val isInteractive: Boolean
        get() = pm?.isInteractive ?: true

    private var lastArt: Bitmap? = null
    private var lastArtKey: String? = null

    @Volatile
    private var artGeneration = 0

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = refresh()
        override fun onMetadataChanged(metadata: MediaMetadata?) = refresh()
        override fun onSessionDestroyed() = refresh()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            onStateChanged()
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            val msm = context.getSystemService(MediaSessionManager::class.java)
            sessionManager = msm
            if (msm != null) {
                msm.addOnActiveSessionsChangedListener(this, null, main)
                rebind(msm.getActiveSessions(null))
            }
        } catch (t: Throwable) {
            log("MediaSessionManager unavailable", t)
        }
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            context.registerReceiver(screenReceiver, filter, null, main, Context.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            log("Screen receiver registration failed", t)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        artGeneration++
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(this)
        } catch (_: Throwable) {
        }
        for (c in controllers) {
            try {
                c.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        controllers.clear()
        try {
            context.unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        }
        playing = false
        activePackage = null
        activeUid = -1
        lastArt = null
        lastArtKey = null
    }

    override fun onActiveSessionsChanged(list: MutableList<MediaController>?) {
        if (!started) return
        rebind(list)
    }

    private fun rebind(list: List<MediaController>?) {
        for (c in controllers) {
            try {
                c.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        controllers.clear()
        if (list != null) {
            for (c in list) {
                try {
                    c.registerCallback(controllerCallback, main)
                    controllers.add(c)
                } catch (_: Throwable) {
                }
            }
        }
        refresh()
    }

    private fun refresh() {
        if (!started) return
        var active: MediaController? = null
        for (c in controllers) {
            val state = try {
                c.playbackState
            } catch (_: Throwable) {
                null
            }
            if (state != null && state.state == PlaybackState.STATE_PLAYING) {
                active = c
                break
            }
        }

        val nowPlaying = active != null
        val pkg = active?.packageName
        val uid = if (pkg != null) resolveUid(pkg) else -1
        val changed = playing != nowPlaying || activePackage != pkg || activeUid != uid
        playing = nowPlaying
        activePackage = pkg
        activeUid = uid

        if (active != null) {
            val meta = try {
                active.metadata
            } catch (_: Throwable) {
                null
            }
            val art = extractBitmap(meta)
            val key = buildArtKey(pkg, meta)
            if (art !== lastArt || (art == null && key != lastArtKey)) {
                lastArt = art
                lastArtKey = key
                scheduleArtworkProcessing(art)
            }
        }

        if (changed || nowPlaying) {
            onStateChanged()
        }
    }

    private fun resolveUid(packageName: String): Int {
        return try {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            appInfo.uid
        } catch (_: PackageManager.NameNotFoundException) {
            try {
                val userId = Process.myUid() / 100000
                // PackageManager.MATCH_ANY_USER (0x00400000) is hidden in public SDK stubs.
                val appId = context.packageManager.getApplicationInfo(packageName, 0x00400000).uid % 100000
                userId * 100000 + appId
            } catch (_: Throwable) {
                -1
            }
        }
    }

    private fun scheduleArtworkProcessing(bitmap: Bitmap?) {
        val gen = ++artGeneration
        if (bitmap == null) {
            main.post {
                if (started && gen == artGeneration) onArtworkReady(null)
            }
            return
        }
        val exec = worker() ?: return
        exec.execute {
            if (!started || gen != artGeneration) return@execute
            val processed = ArtworkProcessor.process(bitmap)
            main.post {
                if (started && gen == artGeneration) {
                    onArtworkReady(processed)
                } else {
                    processed?.backdrop?.recycle()
                }
            }
        }
    }

    private fun extractBitmap(meta: MediaMetadata?): Bitmap? {
        if (meta == null) return null
        return meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
    }

    private fun buildArtKey(pkg: String?, meta: MediaMetadata?): String {
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        return "$pkg|$title|$artist"
    }
}
