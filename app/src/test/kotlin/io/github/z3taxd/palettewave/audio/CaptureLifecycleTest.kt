package io.github.z3taxd.palettewave.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CaptureLifecycleTest {
    @Test
    fun startStopAndReleaseRunExactlyOnce() {
        val stops = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val lc = CaptureLifecycle<String>(
            threadName = "test-stop",
            stopRecord = { stops.incrementAndGet() },
            releaseRecord = { releases.incrementAndGet() },
        )

        var started = false
        assertTrue(lc.start("rec") { started = true })
        assertTrue(started)
        lc.stop()
        assertNull(lc.awaitStopped())
        lc.release()
        assertEquals(1, stops.get())
        assertEquals(1, releases.get())
    }

    @Test
    fun stopBeforeStartPreventsRecordingStart() {
        val stops = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val lc = CaptureLifecycle<String>(
            threadName = "test-stop-early",
            stopRecord = { stops.incrementAndGet() },
            releaseRecord = { releases.incrementAndGet() },
        )
        lc.stop()
        var started = false
        assertFalse(lc.start("rec") { started = true })
        assertFalse(started)
        lc.release()
        assertNull(lc.awaitStopped())
        assertEquals(1, stops.get())
        assertEquals(1, releases.get())
    }
}
