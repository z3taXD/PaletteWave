package io.github.z3taxd.palettewave.module

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.FutureTask

/**
 * libxposed API 101/102 entry point for PaletteWave (ColorOS 15/16/17 Fluid Cloud real-time spectrum).
 *
 * Scopes:
 * - `com.android.systemui`: intercepts `SystemUIPlugin.apk`'s `CustomLottieView` voice-print
 *   animation (`voice_print_dark*` / `"音频动画"`) and renders a live audio-driven waveform directly
 *   into its `LottieDrawable.draw(Canvas)`.
 * - `system` (`system_server`, optional): relaxes privileged 48 kHz Float32 capture validation
 *   strictly for PaletteWave's tagged UID-filtered music loopback.
 */
class PaletteWaveModule : XposedModule() {
    private val hooks = ReloadableHooks(this)
    private val hookedPlugins: MutableSet<ClassLoader> = Collections.newSetFromMap(WeakHashMap())
    private val cachedVoicePrintJsons = WeakHashMap<Resources, Set<String>>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var controller: FluidCloudController? = null
    private var hostLoader: ClassLoader? = null
    private var serverLoader: ClassLoader? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        if (param.isSystemServer) {
            log(Log.INFO, TAG, "Loaded PaletteWave API $apiVersion in system_server")
            return
        }
        if (param.processName != SYSTEM_UI) return
        try {
            FullRateCaptureHooks(this, hooks, systemServer = false).install(javaClass.classLoader!!)
        } catch (t: Throwable) {
            report("SystemUI full-rate capture hook unavailable; PCM_16BIT/Visualizer remain active", t)
        }
        log(Log.INFO, TAG, "Loaded PaletteWave API $apiVersion in ${param.processName}")
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        installSystemServer(param.classLoader)
    }

    private fun installSystemServer(loader: ClassLoader): Boolean {
        serverLoader = loader
        return try {
            FullRateCaptureHooks(this, hooks, systemServer = true).install(loader)
            true
        } catch (t: Throwable) {
            report("system_server full-rate capture hook unavailable; keeping stock format rules", t)
            false
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        when (param.packageName) {
            SYSTEM_UI -> {
                hostLoader = param.classLoader
                installSystemUiHost(param.classLoader)
            }
            SYSTEM_UI_PLUGIN_PKG -> {
                installPlugin(param.classLoader, "onPackageReady")
            }
        }
    }

    private fun installSystemUiHost(loader: ClassLoader): Boolean {
        var hookedAny = false

        // Primary path verified on ColorOS 17 (PME110 SystemUI.apk): OPlusPluginClassLoader.
        try {
            val oplusLoader = Class.forName(OPLUS_PLUGIN_LOADER, false, loader)
            val loadClass = oplusLoader.getDeclaredMethod("loadClass", String::class.java, Boolean::class.javaPrimitiveType)
            hooks.install(loadClass, "host.oplusPluginLoader") { chain ->
                val result = chain.proceed()
                val cl = chain.thisObject as? ClassLoader
                if (cl != null && !isPluginHooked(cl) && cl.toString().contains(PLUGIN_APK_NAME)) {
                    installPlugin(cl, "OPlusPluginClassLoader")
                }
                result
            }
            hookedAny = true
            log(Log.INFO, TAG, "Watching $OPLUS_PLUGIN_LOADER for $PLUGIN_APK_NAME")
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "$OPLUS_PLUGIN_LOADER unavailable: ${t.message}")
        }

        // Secondary path covering AOSP / ColorOS 15-16 PluginInstance$PluginFactory builds.
        try {
            val factory = Class.forName(PLUGIN_FACTORY, false, loader)
            val createLoader = factory.getDeclaredMethod("createClassLoader")
            hooks.install(createLoader, "host.pluginFactory") { chain ->
                val result = chain.proceed()
                try {
                    val info = Reflect.field(chain.thisObject ?: return@install result, "pluginAppInfo") as? ApplicationInfo
                    if (info?.packageName == SYSTEM_UI_PLUGIN_PKG && result is ClassLoader) {
                        installPlugin(result, "PluginFactory")
                    }
                } catch (_: Throwable) {
                }
                result
            }
            hookedAny = true
        } catch (_: Throwable) {
        }

        return hookedAny
    }

    private fun isPluginHooked(cl: ClassLoader): Boolean = synchronized(hookedPlugins) {
        hookedPlugins.contains(cl)
    }

    @Synchronized
    private fun installPlugin(loader: ClassLoader, via: String): Boolean {
        if (hooks.paused) return false
        synchronized(hookedPlugins) {
            if (!hookedPlugins.add(loader)) return true
        }

        return try {
            val customLottie = Class.forName(CUSTOM_LOTTIE_VIEW, false, loader)
            if (!ImageView::class.java.isAssignableFrom(customLottie)) {
                throw IllegalStateException("$CUSTOM_LOTTIE_VIEW is not an ImageView")
            }
            val lottieBase = customLottie.superclass
                ?: throw IllegalStateException("$CUSTOM_LOTTIE_VIEW has no superclass")

            val drawableField = findLottieDrawableField(lottieBase)
            val drawableClass = drawableField.type
            val drawMethod = drawableClass.getMethod("draw", Canvas::class.java)
            check(!drawMethod.declaringClass.name.startsWith("android.")) {
                "Refusing to hook framework Drawable.draw"
            }
            val pauseMethod = findPauseMethod(drawableClass)

            val jsonHooks = installJsonHooks(customLottie, lottieBase, drawableField)
            installRawResHook(customLottie, lottieBase, drawableField)
            installImageDrawableHook(customLottie, drawableField)

            hooks.install(drawMethod, "plugin.lottieDraw") { chain ->
                val drawable = chain.thisObject as? Drawable ?: return@install chain.proceed()
                val view = drawable.callback as? ImageView
                val canvas = chain.getArg(0) as? Canvas
                val ctrl = controller
                if (view != null && canvas != null && ctrl != null && customLottie.isInstance(view)) {
                    val intercepted = ctrl.interceptDraw(view, drawable, canvas) { target ->
                        pauseLottieDrawable(target, pauseMethod)
                    }
                    if (intercepted) return@install null
                }
                chain.proceed()
            }

            log(
                Log.INFO,
                TAG,
                "Fluid Cloud plugin hooked via $via: base=${lottieBase.name}, drawable=${drawableClass.name}, jsonHooks=$jsonHooks",
            )
            true
        } catch (t: Throwable) {
            synchronized(hookedPlugins) { hookedPlugins.remove(loader) }
            report("Failed to hook $PLUGIN_APK_NAME via $via", t)
            false
        }
    }

    private fun installJsonHooks(customLottie: Class<*>, lottieBase: Class<*>, drawableField: Field): Int {
        val obfuscated = lottieBase.name == "com.airbnb.lottie.a"
        var count = 0
        for (method in lottieBase.declaredMethods) {
            if (Modifier.isStatic(method.modifiers) || method.returnType != Void.TYPE) continue
            val pt = method.parameterTypes
            val isTwoStringJson = pt.size == 2 && pt[0] == String::class.java && pt[1] == String::class.java &&
                (obfuscated || method.name == "setAnimationFromJson")
            val isOneStringJson = pt.size == 1 && pt[0] == String::class.java && method.name == "setAnimationFromJson"
            if (!isTwoStringJson && !isOneStringJson) continue

            hooks.install(method, "plugin.json.${method.name}.${pt.size}") { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? ImageView
                if (view != null && customLottie.isInstance(view)) {
                    val json = chain.getArg(0) as? String
                    val isWave = isVoicePrintJson(view, json)
                    val lottieDrawable = drawableField.get(view) as? Drawable
                    ensureController(view)?.onVoicePrintLoaded(view, lottieDrawable, isWave)
                }
                result
            }
            count++
        }
        check(count > 0) { "No setAnimationFromJson methods found on ${lottieBase.name}" }
        return count
    }

    private fun installRawResHook(customLottie: Class<*>, lottieBase: Class<*>, drawableField: Field) {
        try {
            val setAnimRes = lottieBase.getDeclaredMethod("setAnimation", Int::class.javaPrimitiveType)
            hooks.install(setAnimRes, "plugin.setAnimRes") { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? ImageView
                val resId = chain.getArg(0) as? Int ?: return@install result
                if (view != null && customLottie.isInstance(view) && resId != 0) {
                    val isWave = try {
                        view.resources.getResourceEntryName(resId).contains("voice_print", ignoreCase = true)
                    } catch (_: Resources.NotFoundException) {
                        false
                    }
                    val lottieDrawable = drawableField.get(view) as? Drawable
                    ensureController(view)?.onVoicePrintLoaded(view, lottieDrawable, isWave)
                }
                result
            }
        } catch (_: NoSuchMethodException) {
        }
    }

    private fun installImageDrawableHook(customLottie: Class<*>, drawableField: Field) {
        try {
            val setImage = customLottie.getMethod("setImageDrawable", Drawable::class.java)
            if (setImage.declaringClass.name.startsWith("android.")) return
            hooks.install(setImage, "plugin.setImageDrawable") { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? ImageView
                if (view != null && customLottie.isInstance(view)) {
                    val current = view.drawable
                    val lottieDrawable = drawableField.get(view) as? Drawable
                    if (current != null && lottieDrawable != null && current !== lottieDrawable) {
                        controller?.onRecycledForNonLottie(view)
                    }
                }
                result
            }
        } catch (_: Throwable) {
        }
    }

    private fun isVoicePrintJson(view: ImageView, json: String?): Boolean {
        if (json.isNullOrEmpty() || json.length > MAX_VOICE_PRINT_JSON_LEN) return false
        if (json.contains(VOICE_PRINT_MARK)) return true
        val known = knownVoicePrintAssets(view.resources)
        return known.contains(json)
    }

    private fun knownVoicePrintAssets(res: Resources): Set<String> = synchronized(cachedVoicePrintJsons) {
        cachedVoicePrintJsons.getOrPut(res) {
            val set = HashSet<String>(2)
            for (name in arrayOf("voice_print_dark", "voice_print_dark_15hz")) {
                val id = res.getIdentifier(name, "raw", SYSTEM_UI_PLUGIN_PKG)
                if (id == 0) continue
                try {
                    res.openRawResource(id).use { input ->
                        val bytes = input.readBytes()
                        if (bytes.size <= MAX_VOICE_PRINT_JSON_LEN) {
                            set.add(String(bytes, StandardCharsets.UTF_8))
                        }
                    }
                } catch (_: Exception) {
                }
            }
            set
        }
    }

    private fun findLottieDrawableField(lottieBase: Class<*>): Field {
        var fallback: Field? = null
        for (f in lottieBase.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            if (Drawable::class.java.isAssignableFrom(f.type)) {
                f.isAccessible = true
                if (Animatable::class.java.isAssignableFrom(f.type)) return f
                if (fallback == null) fallback = f
            }
        }
        return fallback ?: throw NoSuchFieldException("LottieDrawable field not found on ${lottieBase.name}")
    }

    private fun findPauseMethod(drawableClass: Class<*>): Method? {
        for (name in arrayOf("pauseAnimation", "j", "stop")) {
            if (name == "j" && drawableClass.name != "com.airbnb.lottie.b") continue
            try {
                return drawableClass.getMethod(name).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
            }
        }
        return null
    }

    private fun pauseLottieDrawable(drawable: Drawable, pauseMethod: Method?) {
        try {
            if (pauseMethod != null) {
                pauseMethod.invoke(drawable)
            } else if (drawable is Animatable) {
                drawable.stop()
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun ensureController(view: ImageView): FluidCloudController? {
        if (hooks.paused) return null
        controller?.let { return it }
        val appContext = currentApplication() ?: view.context.applicationContext ?: view.context
        val created = FluidCloudController(appContext) { level, msg, err ->
            if (err != null) log(level, TAG, msg, err) else log(level, TAG, msg)
        }
        created.start()
        controller = created
        return created
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (!hooks.pause()) {
            log(Log.WARN, TAG, "Hot reload deferred: hook invocation in flight")
            return false
        }
        return try {
            val saved = HashMap<String, Any>()
            hostLoader?.let { saved["hostLoader"] = it }
            serverLoader?.let { saved["serverLoader"] = it }
            synchronized(hookedPlugins) {
                saved["plugins"] = ArrayList(hookedPlugins)
                hookedPlugins.clear()
            }
            val activeController = synchronized(this) { controller.also { controller = null } }
            val retired = if (activeController != null) {
                onMain { activeController.shutdown(RELOAD_TIMEOUT_MS) }
            } else {
                true
            }
            check(retired) { "PaletteWave capture worker did not retire cleanly" }
            param.setSavedInstanceState(saved)
            log(Log.INFO, TAG, "Old PaletteWave generation ready for hot reload")
            true
        } catch (t: Throwable) {
            report("Hot reload aborted; resuming current generation", t)
            hooks.resume()
            false
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        val state = param.savedInstanceState as? Map<*, *>
        hooks.adopt(param.oldHookHandles)
        try {
            if (param.isSystemServer) {
                val loader = state?.get("serverLoader") as? ClassLoader
                if (loader != null) installSystemServer(loader)
            } else if (param.processName == SYSTEM_UI) {
                try {
                    FullRateCaptureHooks(this, hooks, systemServer = false).install(javaClass.classLoader!!)
                } catch (_: Throwable) {
                }
                val host = (state?.get("hostLoader") as? ClassLoader) ?: currentApplication()?.classLoader
                if (host != null) {
                    hostLoader = host
                    installSystemUiHost(host)
                }
                (state?.get("plugins") as? List<*>)?.filterIsInstance<ClassLoader>()?.forEach { cl ->
                    installPlugin(cl, "hotReload")
                }
            }
            log(Log.INFO, TAG, "Hot reload complete in ${param.processName}")
        } finally {
            hooks.finishAdoption()
        }
    }

    private fun currentApplication(): Application? = try {
        Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication")
            .invoke(null) as? Application
    } catch (_: Throwable) {
        null
    }

    private fun <T> onMain(action: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        val task = FutureTask(action)
        check(main.post(task)) { "Main looper unavailable" }
        return task.get()
    }

    private fun report(message: String, error: Throwable) {
        log(Log.ERROR, TAG, message, error)
    }

    private companion object {
        const val TAG = "PaletteWave"
        const val SYSTEM_UI = "com.android.systemui"
        const val SYSTEM_UI_PLUGIN_PKG = "com.oplus.systemui.plugins"
        const val PLUGIN_APK_NAME = "SystemUIPlugin.apk"
        const val OPLUS_PLUGIN_LOADER = "com.android.systemui.shared.plugins.OPlusPluginClassLoader"
        const val PLUGIN_FACTORY = "com.android.systemui.shared.plugins.PluginInstance\$PluginFactory"
        const val CUSTOM_LOTTIE_VIEW = "com.oplus.systemui.plugins.shared.template.component.view.CustomLottieView"
        const val VOICE_PRINT_MARK = "音频动画"
        const val MAX_VOICE_PRINT_JSON_LEN = 262_144
        const val RELOAD_TIMEOUT_MS = 5_000L
    }
}
