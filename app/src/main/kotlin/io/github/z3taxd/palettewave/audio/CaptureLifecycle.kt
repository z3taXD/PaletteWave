package io.github.z3taxd.palettewave.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns an audio recorder without ever blocking the caller of [stop] on binder/AudioFlinger IPC.
 */
internal class CaptureLifecycle<T : Any>(
    threadName: String,
    private val stopRecord: (T) -> Unit,
    private val releaseRecord: (T) -> Unit,
) {
    private val lock = Any()
    private val stopRequested = AtomicBoolean(false)
    private val stopFinished = CountDownLatch(1)
    private var record: T? = null
    private var recordStopped = false
    private var stopFailure: Throwable? = null
    private val stopThread = Thread(
        {
            try {
                synchronized(lock) { stopLocked() }
            } catch (t: Throwable) {
                stopFailure = t
            } finally {
                stopFinished.countDown()
            }
        },
        threadName,
    )

    val isStopped: Boolean get() = stopRequested.get()

    fun start(next: T, startAction: (T) -> Unit): Boolean = synchronized(lock) {
        check(record == null) { "Previous recorder has not been released" }
        record = next
        recordStopped = false
        if (isStopped) return@synchronized false
        startAction(next)
        true
    }

    fun stop() {
        if (stopRequested.compareAndSet(false, true)) {
            stopThread.start()
        }
    }

    fun release() = synchronized(lock) {
        val current = record ?: return@synchronized
        try {
            stopLocked()
        } finally {
            record = null
            releaseRecord(current)
        }
    }

    fun awaitStopped(): Throwable? {
        stop()
        var interrupted = false
        try {
            while (true) {
                try {
                    stopFinished.await()
                    stopThread.join()
                    return stopFailure
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun stopLocked() {
        val current = record ?: return
        if (!recordStopped) {
            stopRecord(current)
            recordStopped = true
        }
    }
}
