package io.github.z3taxd.palettewave.module

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.reflect.Executable

/**
 * Manages libxposed API 101/102 hooks with protective exception mode and safe hot-reload adoption.
 */
internal class ReloadableHooks(private val module: XposedInterface) {
    private val previous = ArrayList<HookHandle>()
    private val installed = ArrayList<HookHandle>()

    @Volatile
    var paused = false
        private set

    private var inFlight = 0

    private val supportsApi102: Boolean
        get() = try {
            module.apiVersion >= XposedInterface.API_102
        } catch (_: Throwable) {
            false
        }

    @Synchronized
    fun pause(): Boolean {
        if (inFlight != 0) return false
        paused = true
        return true
    }

    @Synchronized
    fun resume() {
        paused = false
    }

    @Synchronized
    fun adopt(handles: List<HookHandle>) {
        previous.addAll(handles)
    }

    @Synchronized
    fun install(method: Executable, id: String, hooker: Hooker): HookHandle? {
        if (paused) return null
        method.isAccessible = true
        val guarded = Hooker { chain ->
            val admitted = synchronized(this) {
                if (paused) {
                    false
                } else {
                    inFlight++
                    true
                }
            }
            if (!admitted) {
                chain.proceed()
            } else {
                try {
                    hooker.intercept(chain)
                } finally {
                    synchronized(this) { inFlight-- }
                }
            }
        }

        if (supportsApi102) {
            val old = previous.firstOrNull { it.executable == method && it.id == id }
            if (old != null) {
                val replaced = old.replaceHook(guarded)
                previous.remove(old)
                installed.add(replaced)
                return replaced
            }
        }

        val builder = module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE)
        if (supportsApi102) {
            builder.setId(id)
        }
        val handle = builder.intercept(guarded)
        installed.add(handle)
        return handle
    }

    @Synchronized
    fun finishAdoption() {
        for (handle in previous) {
            try {
                handle.unhook()
            } catch (_: Throwable) {
            }
        }
        previous.clear()
    }
}
