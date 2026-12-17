@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.security

import android.os.IBinder
import android.view.WindowManager
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.hookBefore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [FeatureHook] entry activating `WindowManagerService` / `WindowState` screenshot restrictions
 * bypass inside `system_server`.
 */
object ScreenshotServerFeature : FeatureHook {
    override val name = "Screenshot-Server"
    override val targets = setOf(ProcessTarget.SYSTEM_SERVER)
    override fun onHook(ctx: HookContext) = ScreenshotHook.hookSystemServer(ctx)
}

/**
 * [FeatureHook] entry initializing screenshot preference sync inside SystemUI.
 */
object ScreenshotSystemUiFeature : FeatureHook {
    override val name = "Screenshot-SystemUI"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)
    override fun onHook(ctx: HookContext) = ScreenshotHook.hookSystemUI(ctx)
}

/**
 * [FeatureHook] entry intercepting `SurfaceControl.Builder#setSecure` in non-SystemUI apps
 * and `system_server`.
 */
object ScreenshotAppFeature : FeatureHook {
    override val name = "Screenshot-App"
    override val targets = setOf(ProcessTarget.NON_SYSTEM_UI_APP, ProcessTarget.SYSTEM_SERVER)
    override fun onHook(ctx: HookContext) = ScreenshotHook.hookApp(ctx)
}

/**
 * Bypasses `FLAG_SECURE` system-wide to enable unrestricted screenshots and screen recordings
 * in restricted apps (such as Banking apps or Incognito tabs).
 *
 * Hooks `SurfaceControl.Builder.setSecure()` at the application layer and
 * `WindowManagerService` / `WindowState` inside `system_server`.
 */
object ScreenshotHook {

    private const val TAG = "Screenshot"

    @Volatile internal var isEnabled = true
    @Volatile private var isSystemHooked = false
    private val observerRegistered = AtomicBoolean(false)

    /**
     * Intercepts application-level `SurfaceControl.Builder#setSecure(boolean)` calls.
     *
     * @param ctx Active process [HookContext].
     */
    fun hookApp(ctx: HookContext) {
        bindSettings(ctx)
        runCatching {
            val builderClass = ctx.classLoader.loadClass("android.view.SurfaceControl" + '$' + "Builder")
            ctx.module.hook(builderClass.getDeclaredMethod("setSecure", Boolean::class.java)).intercept { chain ->
                val requestedSecure = chain.args.getOrNull(0) as? Boolean ?: false
                if (isEnabled && requestedSecure) {
                    Logger.d(TAG, "Active", "Forced SurfaceControl.setSecure(false)")
                    chain.proceed(arrayOf(false))
                } else {
                    chain.proceed()
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "SurfaceControl.Builder absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook SurfaceControl.Builder", e)
            }
        }
    }

    /**
     * Synchronizes screenshot bypass settings inside SystemUI.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    fun hookSystemUI(ctx: HookContext) {
        Logger.i(TAG, "Init", "Initializing ScreenshotHook for [SystemUI]")
        bindSettings(ctx)
    }

    /**
     * Strips `FLAG_SECURE` inside `WindowManagerService` and overrides `WindowState#isSecureLocked`.
     *
     * @param ctx Active SystemServer [HookContext].
     */
    fun hookSystemServer(ctx: HookContext) {
        if (isSystemHooked) return
        bindSettings(ctx)

        val realClassLoader = runCatching {
            val smClass = ctx.classLoader.loadClass("android.os.ServiceManager")
            val getService = smClass.getDeclaredMethod("getService", String::class.java)
            val binder = getService.invoke(null, "window") as IBinder
            binder.javaClass.classLoader
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to unwrap window binder ClassLoader; using base ClassLoader: ${e.message}")
        }.getOrNull() ?: ctx.classLoader

        runCatching {
            val wmsClass = realClassLoader.loadClass("com.android.server.wm.WindowManagerService")
            val windowMethods = listOf("addWindow", "relayoutWindow")
            wmsClass.declaredMethods.filter { it.name in windowMethods }.forEach { method ->
                ctx.module.hookBefore(method) { chain ->
                    if (isEnabled) {
                        val attrs = chain.args.firstOrNull { it is WindowManager.LayoutParams } as? WindowManager.LayoutParams
                        attrs?.let {
                            if ((it.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                                it.flags = it.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                                Logger.i(TAG, "Active", "Stripped FLAG_SECURE in WMS.${method.name}")
                            }
                        }
                    }
                }
            }

            val wsClass = realClassLoader.loadClass("com.android.server.wm.WindowState")
            wsClass.declaredMethods.filter { it.name == "isSecureLocked" }.forEach { method ->
                ctx.module.hook(method).intercept { chain ->
                    val result = chain.proceed()
                    if (isEnabled && result == true) {
                        Logger.d(TAG, "Active", "WindowState.isSecureLocked() forced to false")
                        false
                    } else {
                        result
                    }
                }
            }

            isSystemHooked = true
            Logger.i(TAG, "Init", "Successfully initialized ScreenshotHook for [SystemServer]")
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "WindowManagerService / WindowState absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to apply WindowManagerService hooks", e)
            }
        }
    }

    /** Updates volatile [isEnabled] state from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS)
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        isEnabled = true
        isSystemHooked = false
        observerRegistered.set(false)
    }

    private fun bindSettings(ctx: HookContext) {
        applySettingsSnapshot(ctx.settings)
        if (observerRegistered.compareAndSet(false, true)) {
            ctx.settings.observe(setOf(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS)) {
                applySettingsSnapshot(ctx.settings)
                Logger.i(TAG, "Sync", "Setting [enable_unrestricted_screenshots] updated to $isEnabled")
            }
            ctx.runtime.onContextReady {
                applySettingsSnapshot(ctx.settings)
            }
        }
    }
}
