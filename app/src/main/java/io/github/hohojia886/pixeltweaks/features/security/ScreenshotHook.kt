@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.security

import android.os.IBinder
import android.view.WindowManager
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [FeatureHook] entry activating `WindowManagerService` / `WindowState`, screenshot listener,
 * and screen-recording callback suppression inside `system_server`.
 */
object ScreenshotServerFeature : FeatureHook {
    override val name = "Screenshot-Server"
    override val targets = setOf(ProcessTarget.SYSTEM_SERVER)
    override fun onHook(ctx: HookContext) = ScreenshotHook.hookSystemServer(ctx)
}

/**
 * [FeatureHook] entry intercepting `SurfaceControl.Builder#setSecure` and app-level screenshot
 * / screen-recording callback registrations in non-SystemUI apps and `system_server`.
 */
object ScreenshotAppFeature : FeatureHook {
    override val name = "Screenshot-App"
    override val targets = setOf(ProcessTarget.NON_SYSTEM_UI_APP, ProcessTarget.SYSTEM_SERVER)
    override fun onHook(ctx: HookContext) = ScreenshotHook.hookApp(ctx)
}

/**
 * Bypasses `FLAG_SECURE`, screenshot detection callbacks (Android 14+), and screen-recording
 * visibility callbacks (Android 15+) system-wide to enable unrestricted screenshots and screen
 * recordings in restricted apps (such as banking apps or incognito tabs).
 */
object ScreenshotHook {

    private const val TAG = "Screenshot"

    /** Matches `WindowManager.SCREEN_RECORDING_STATE_NOT_VISIBLE` (API 35+). */
    internal const val SCREEN_RECORDING_STATE_NOT_VISIBLE = 0

    @Volatile internal var isEnabled = true
    @Volatile private var isSystemHooked = false
    @Volatile private var isAppHooked = false
    private val observerRegistered = AtomicBoolean(false)

    /**
     * Evaluates whether screenshot detection callbacks (`ScreenCaptureObserver#onScreenCaptured` /
     * `notifyScreenshotListeners`) should be suppressed right now.
     */
    internal fun shouldSuppressScreenshotNotification(): Boolean = isEnabled

    /**
     * Evaluates whether an app-side `ScreenRecordingCallbacks#notifyCallbacks` state transition
     * should be suppressed to hide active screen recording from app listeners.
     *
     * @param args Argument list passed to `notifyCallbacks`.
     */
    internal fun shouldSuppressScreenRecordingStateCallback(args: List<Any?>): Boolean {
        if (!isEnabled) return false
        val state = args.firstOrNull { it is Int } as? Int
        return state != SCREEN_RECORDING_STATE_NOT_VISIBLE
    }

    /**
     * Normalizes an initial `@ScreenRecordingState` integer returned to an app registering a
     * screen-recording callback so active recordings report as not visible while enabled.
     *
     * @param actualState Raw integer state returned by the framework.
     */
    internal fun resolveScreenRecordingInitialState(actualState: Int): Int =
        if (isEnabled) SCREEN_RECORDING_STATE_NOT_VISIBLE else actualState

    /**
     * Normalizes the initial boolean recording-visibility state returned by
     * `ScreenRecordingCallbackController#register` / `WMS#registerScreenRecordingCallback`.
     *
     * @param currentlyVisible Raw boolean state returned after registering the callback.
     */
    internal fun resolveScreenRecordingInitialState(currentlyVisible: Boolean): Boolean =
        if (isEnabled) false else currentlyVisible

    /**
     * Evaluates whether a `ScreenRecordingCallbackController#dispatchCallbacks` invocation should
     * be suppressed to avoid notifying apps of an active screen recording.
     *
     * When enabled, visible notifications (`visible != false`) are suppressed, while explicit
     * stop-recording notifications (`visible == false`) pass through cleanly.
     *
     * @param args Argument list passed to `dispatchCallbacks`.
     */
    internal fun shouldSuppressScreenRecordingDispatch(args: List<Any?>): Boolean {
        if (!isEnabled) return false
        val visibleFlag = args.firstOrNull { it is Boolean } as? Boolean
        return visibleFlag != false
    }

    /**
     * Intercepts application-level `SurfaceControl.Builder#setSecure(boolean)`, Android 14+
     * `ScreenCaptureCallbackHandler$ScreenCaptureObserver#onScreenCaptured`, Android 15+
     * `WindowManagerImpl#addScreenRecordingCallback` (post-`proceed()` initial state masking),
     * and `ScreenRecordingCallbacks#notifyCallbacks`.
     *
     * Keeping framework registration intact allows apps to unregister callbacks without crashes
     * and restores native visibility notifications immediately when toggled off.
     *
     * @param ctx Active process [HookContext].
     */
    fun hookApp(ctx: HookContext) {
        if (isAppHooked) return
        bindSettings(ctx)
        val appHealth = FeatureHealthGuard.handleFor(ScreenshotAppFeature.name)

        runCatching {
            val builderClass = ctx.classLoader.loadClass("android.view.SurfaceControl" + '$' + "Builder")
            val setSecureMethod = builderClass.getDeclaredMethod("setSecure", Boolean::class.java)
            ctx.module.hook(setSecureMethod).intercept { chain ->
                val forceUnsecure = if (!appHealth.isTripped) {
                    try {
                        val requestedSecure = chain.args.getOrNull(0) as? Boolean ?: false
                        val force = isEnabled && requestedSecure
                        appHealth.recordSuccess()
                        if (force) {
                            Logger.d(TAG, "Active", "Forced SurfaceControl.setSecure(false)")
                        }
                        force
                    } catch (e: VirtualMachineError) {
                        throw e
                    } catch (t: Throwable) {
                        appHealth.recordFailure(t, "${setSecureMethod.name}#pre")
                        false
                    }
                } else {
                    false
                }
                if (forceUnsecure) chain.proceed(arrayOf(false)) else chain.proceed()
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "SurfaceControl.Builder absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook SurfaceControl.Builder", e)
            }
        }

        runCatching {
            val observerClass = ctx.classLoader.loadClass(
                "android.app.ScreenCaptureCallbackHandler" + '$' + "ScreenCaptureObserver"
            )
            observerClass.declaredMethods.filter {
                it.name == "onScreenCaptured" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                ctx.module.hookInterceptGuarded(method, appHealth) {
                    if (shouldSuppressScreenshotNotification()) {
                        Logger.d(TAG, "Active", "Suppressed ScreenCaptureObserver#onScreenCaptured")
                        null
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "ScreenCaptureCallbackHandler.ScreenCaptureObserver absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook ScreenCaptureObserver#onScreenCaptured", e)
            }
        }

        runCatching {
            val wmImplClass = ctx.classLoader.loadClass("android.view.WindowManagerImpl")
            wmImplClass.declaredMethods.filter {
                it.name == "addScreenRecordingCallback" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                hookScreenRecordingRegister(ctx, method, appHealth, "WindowManagerImpl#addScreenRecordingCallback")
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "WindowManagerImpl absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook WindowManagerImpl#addScreenRecordingCallback", e)
            }
        }

        runCatching {
            val callbacksClass = ctx.classLoader.loadClass("android.view.ScreenRecordingCallbacks")
            callbacksClass.declaredMethods.filter {
                it.name == "notifyCallbacks" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                ctx.module.hookInterceptGuarded(method, appHealth) { chain ->
                    if (shouldSuppressScreenRecordingStateCallback(chain.args)) {
                        Logger.d(TAG, "Active", "Suppressed ScreenRecordingCallbacks#notifyCallbacks")
                        null
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "ScreenRecordingCallbacks absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook ScreenRecordingCallbacks#notifyCallbacks", e)
            }
        }

        isAppHooked = true
    }

    /**
     * Strips `FLAG_SECURE`, overrides `WindowState#isSecureLocked`, suppresses `notifyScreenshotListeners`,
     * and masks active screen-recording visibility callbacks inside `system_server`.
     *
     * @param ctx Active SystemServer [HookContext].
     */
    fun hookSystemServer(ctx: HookContext) {
        if (isSystemHooked) return
        bindSettings(ctx)
        val serverHealth = FeatureHealthGuard.handleFor(ScreenshotServerFeature.name)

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
                ctx.module.hookBeforeGuarded(method, serverHealth) { chain ->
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

            wmsClass.declaredMethods.filter {
                it.name == "registerScreenRecordingCallback" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                hookScreenRecordingRegister(ctx, method, serverHealth, "WMS#registerScreenRecordingCallback")
            }

            val wsClass = realClassLoader.loadClass("com.android.server.wm.WindowState")
            wsClass.declaredMethods.filter { it.name == "isSecureLocked" }.forEach { method ->
                ctx.module.hookInterceptGuarded(method, serverHealth) {
                    if (isEnabled) {
                        Logger.d(TAG, "Active", "WindowState.isSecureLocked() forced to false")
                        false
                    } else {
                        HookProceed
                    }
                }
            }

            hookScreenshotNotificationSuppression(ctx, realClassLoader, serverHealth)
            hookScreenRecordingController(ctx, realClassLoader, serverHealth)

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

    private fun hookScreenshotNotificationSuppression(
        ctx: HookContext,
        realClassLoader: ClassLoader,
        serverHealth: FeatureCircuitHandle,
    ) {
        listOf(
            "com.android.server.wm.WindowManagerService",
            "com.android.server.wm.ActivityTaskManagerService",
        ).forEach { className ->
            runCatching {
                val serviceClass = realClassLoader.loadClass(className)
                serviceClass.declaredMethods.filter {
                    it.name == "notifyScreenshotListeners" && !Modifier.isAbstract(it.modifiers)
                }.forEach { method ->
                    ctx.module.hookInterceptGuarded(method, serverHealth) {
                        if (shouldSuppressScreenshotNotification()) {
                            Logger.d(TAG, "Active", "Suppressed $className#notifyScreenshotListeners")
                            if (List::class.java.isAssignableFrom(method.returnType)) {
                                emptyList<Any>()
                            } else {
                                null
                            }
                        } else {
                            HookProceed
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "$className absent in ClassLoader")
                } else {
                    Logger.e(TAG, "Error", "Failed hooking $className#notifyScreenshotListeners", e)
                }
            }
        }
    }

    private fun hookScreenRecordingController(
        ctx: HookContext,
        realClassLoader: ClassLoader,
        serverHealth: FeatureCircuitHandle,
    ) {
        runCatching {
            val controllerClass = realClassLoader.loadClass("com.android.server.wm.ScreenRecordingCallbackController")
            controllerClass.declaredMethods.filter {
                it.name == "register" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                hookScreenRecordingRegister(ctx, method, serverHealth, "ScreenRecordingCallbackController#register")
            }

            controllerClass.declaredMethods.filter {
                it.name == "dispatchCallbacks" && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                ctx.module.hookInterceptGuarded(method, serverHealth) { chain ->
                    if (shouldSuppressScreenRecordingDispatch(chain.args)) {
                        Logger.d(TAG, "Active", "Suppressed ScreenRecordingCallbackController#dispatchCallbacks")
                        null
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "ScreenRecordingCallbackController absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed hooking ScreenRecordingCallbackController", e)
            }
        }
    }

    /**
     * Hooks callback registration methods so the framework still stores the caller's Binder
     * (enabling live recovery when the toggle turns OFF) while masking active visibility on return.
     */
    private fun hookScreenRecordingRegister(
        ctx: HookContext,
        method: Method,
        serverHealth: FeatureCircuitHandle,
        label: String,
    ) {
        ctx.module.hook(method).intercept { chain ->
            val actualResult = chain.proceed()
            if (!serverHealth.isTripped) {
                try {
                    val overridden = when (actualResult) {
                        is Boolean -> resolveScreenRecordingInitialState(actualResult)
                        is Int -> resolveScreenRecordingInitialState(actualResult)
                        else -> actualResult
                    }
                    serverHealth.recordSuccess()
                    if (overridden != actualResult) {
                        Logger.d(TAG, "Active", "Overrode $label -> $overridden")
                    }
                    return@intercept overridden
                } catch (e: VirtualMachineError) {
                    throw e
                } catch (t: Throwable) {
                    serverHealth.recordFailure(t, "${method.name}#post")
                }
            }
            actualResult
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
        isAppHooked = false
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
