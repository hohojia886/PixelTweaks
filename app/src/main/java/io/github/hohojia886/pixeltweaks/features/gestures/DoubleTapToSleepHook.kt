/*
 * This file is a derivative work based on siavash79/PixelXpert (GPL-3.0),
 * originally written in Java, translated and adapted to Kotlin.
 *
 * Copyright (C) siavash79 & ElTifo (original authors, PixelXpert)
 * Copyright (C) 2026 PixelTweaks (modifications)
 *
 * Modified on 2026-08-25: Added double tap to sleep gestures.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.gestures

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Handles double-tap gestures on status bar, lockscreen, and launcher workspace to turn off the screen.
 * Uses touch distance slop math, `40ms..400ms` tap windows, `MotionEvent.downTime` deduplication,
 * bouncer typing protection, and wake-guard timing.
 */
object DoubleTapToSleepHook : FeatureHook {

    override val name = "DoubleTapToSleep"
    override val targets = setOf(ProcessTarget.SYSTEM_UI, ProcessTarget.LAUNCHER)

    private const val TAG = "DT2S"

    /** Minimum inter-tap interval matching AOSP `DOUBLE_TAP_MIN_TIME` to filter phantom bounce events. */
    internal const val MIN_DOUBLE_TAP_INTERVAL_MS = 40L

    /** Maximum inter-tap interval before a double-tap sequence expires. */
    internal const val MAX_DOUBLE_TAP_INTERVAL_MS = 400L

    /** Maximum press duration for a tap to remain eligible as the first tap of a double-tap. */
    internal const val MAX_TAP_HOLD_MS = 250L

    /** Minimum cooldown after screen wake to suppress accidental unlock-time sleeps. */
    private const val WAKE_GUARD_MS = 500L

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_DT_LAUNCHER,
        PreferenceKeys.ENABLE_DT_LOCKSCREEN,
        PreferenceKeys.ENABLE_DT_STATUSBAR,
    )

    private val isHooked = AtomicBoolean(false)

    @Volatile internal var isDtLauncherEnabled = true
    @Volatile internal var isDtLockscreenEnabled = true
    @Volatile internal var isDtStatusbarEnabled = true

    @Volatile private var isBouncerShowing = false
    internal val isBouncerShowingForTest: Boolean
        get() = isBouncerShowing
    @Volatile private var lastUnlockInteractionTime = 0L
    @Volatile internal var lastWakeTime = 0L

    private var lastDownEventTime = -1L
    private var lastDownTime = 0L
    private var lastDownX = 0f
    private var lastDownY = 0f

    @Volatile private var keyguardViewManagerRef: java.lang.ref.WeakReference<Any>? = null
    @Volatile private var cachedBouncerQueryMethod: Method? = null
    @Volatile private var cachedGoToSleepMethod: Method? = null

    private val screenListener: (Boolean) -> Unit = { screenOn ->
        if (screenOn) {
            lastWakeTime = SystemClock.uptimeMillis()
        }
    }

    /**
     * Installs gesture hooks matching the current process (`SystemUI` vs `Launcher`) and binds live settings.
     *
     * @param ctx Active process [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "DoubleTapToSleepHook already installed in ${ctx.packageName}")
            return
        }
        applySettingsSnapshot(ctx.settings)
        Logger.i("Hook", "Started", "Initializing DoubleTapToSleepHook in ${ctx.packageName} (L=$isDtLauncherEnabled, LS=$isDtLockscreenEnabled, SB=$isDtStatusbarEnabled)")

        ctx.settings.observe(WATCHED_KEYS) {
            val prevL = isDtLauncherEnabled
            val prevLS = isDtLockscreenEnabled
            val prevSB = isDtStatusbarEnabled
            applySettingsSnapshot(ctx.settings)
            if (prevL != isDtLauncherEnabled || prevLS != isDtLockscreenEnabled || prevSB != isDtStatusbarEnabled) {
                Logger.i(TAG, "Success", "DT2S updated: L=$isDtLauncherEnabled, LS=$isDtLockscreenEnabled, SB=$isDtStatusbarEnabled")
            }
        }

        if (ctx.packageName == IpcContract.SYSTEMUI_PACKAGE) {
            ctx.runtime.onContextReady { app ->
                IpcContract.registerSleepReceiver(app, ctx.runtime.moduleUid) {
                    if (isDtLauncherEnabled) {
                        Logger.i(TAG, "Running", "Executing sleep request from Launcher")
                        triggerSleep(app)
                    }
                }
                io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.ensureRegistered(app)
                io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.addScreenListener(screenListener)
            }
            applySystemUIHooks(ctx.module, ctx.classLoader)
        } else if (ctx.packageName in IpcContract.LAUNCHER_PACKAGES) {
            applyLauncherHooks(ctx.module, ctx.classLoader)
        }
    }

    /** Updates volatile fields directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isDtLauncherEnabled = settings.getBoolean(PreferenceKeys.ENABLE_DT_LAUNCHER)
        isDtLockscreenEnabled = settings.getBoolean(PreferenceKeys.ENABLE_DT_LOCKSCREEN)
        isDtStatusbarEnabled = settings.getBoolean(PreferenceKeys.ENABLE_DT_STATUSBAR)
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.removeScreenListener(screenListener)
        isHooked.set(false)
        isDtLauncherEnabled = true
        isDtLockscreenEnabled = true
        isDtStatusbarEnabled = true
        isBouncerShowing = false
        keyguardViewManagerRef = null
        cachedBouncerQueryMethod = null
        cachedGoToSleepMethod = null
        lastUnlockInteractionTime = 0L
        lastWakeTime = 0L
        lastDownEventTime = -1L
        lastDownTime = 0L
        lastDownX = 0f
        lastDownY = 0f
    }

    /**
     * Evaluates an `ACTION_DOWN` gesture event against double-tap timing (`40ms..400ms`), spatial slop,
     * wake cooldown, and `MotionEvent.downTime` gesture identity deduplication.
     *
     * @param downEventTimeMs Hardware gesture start timestamp from `MotionEvent.downTime`.
     * @param nowUptimeMs Current uptime milliseconds when the hook observes the event.
     * @param x Raw X coordinate in screen pixels.
     * @param y Raw Y coordinate in screen pixels.
     * @param maxDoubleTapDistancePx Maximum allowed Euclidean distance between the two taps.
     * @return `true` when this down event completes a valid double-tap; `false` otherwise.
     */
    internal fun evaluateDoubleTapDown(
        downEventTimeMs: Long,
        nowUptimeMs: Long,
        x: Float,
        y: Float,
        maxDoubleTapDistancePx: Float,
    ): Boolean {
        if (lastWakeTime > 0L && (nowUptimeMs - lastWakeTime) in 0L until WAKE_GUARD_MS) {
            return false
        }

        // Ignore duplicate callbacks carrying the exact same hardware MotionEvent.downTime so
        // re-dispatched or multi-pass intercept calls never interpret a single tap as two taps.
        if (lastDownEventTime >= 0L && downEventTimeMs == lastDownEventTime) {
            return false
        }

        val eventDelta = if (lastDownEventTime >= 0L) downEventTimeMs - lastDownEventTime else -1L
        val wallDelta = if (lastDownTime > 0L) nowUptimeMs - lastDownTime else -1L
        val dx = x - lastDownX
        val dy = y - lastDownY
        val distance = sqrt((dx * dx + dy * dy).toDouble())

        val isDoubleTap = lastDownEventTime >= 0L &&
            eventDelta in MIN_DOUBLE_TAP_INTERVAL_MS..MAX_DOUBLE_TAP_INTERVAL_MS &&
            wallDelta in MIN_DOUBLE_TAP_INTERVAL_MS..MAX_DOUBLE_TAP_INTERVAL_MS &&
            distance < maxDoubleTapDistancePx

        if (isDoubleTap) {
            lastDownEventTime = -1L
            lastDownTime = 0L
            return true
        }

        lastDownEventTime = downEventTimeMs
        lastDownTime = nowUptimeMs
        lastDownX = x
        lastDownY = y
        return false
    }

    /** Clears pending double-tap state on multi-touch, cancellation, or excessive finger drag. */
    internal fun clearPendingTap() {
        lastDownEventTime = -1L
        lastDownTime = 0L
    }

    /**
     * Evaluates whether swipe displacement has exceeded [touchSlopPx], invalidating an in-flight double-tap.
     */
    internal fun isDragExceeded(dx: Float, dy: Float, touchSlopPx: Float): Boolean =
        (dx * dx + dy * dy) > (touchSlopPx * touchSlopPx)

    /** Returns `true` when an `ACTION_UP` hold duration exceeds [maxHoldMs]. */
    internal fun isHoldExceeded(holdDurationMs: Long, maxHoldMs: Long = MAX_TAP_HOLD_MS): Boolean =
        holdDurationMs > maxHoldMs

    /** Exposes [processTouch] for deterministic unit testing. */
    internal fun processTouchForTest(ev: MotionEvent, view: View, isLauncher: Boolean): Boolean =
        processTouch(ev, view, isLauncher)

    /**
     * Resolves the concrete single-`MotionEvent` `onTouchEvent` method declared on `Workspace` or
     * its launcher superclass (e.g. `PagedView`), stopping strictly before `ViewGroup` / `View`.
     */
    internal fun resolveLauncherTouchMethod(wsClass: Class<*>): Method? {
        var current: Class<*>? = wsClass
        while (current != null &&
            current != ViewGroup::class.java &&
            current != View::class.java &&
            current != Any::class.java
        ) {
            val match = current.declaredMethods.find { m ->
                m.name == "onTouchEvent" &&
                    !Modifier.isAbstract(m.modifiers) &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == MotionEvent::class.java
            }
            if (match != null) return match
            current = current.superclass
        }
        return null
    }

    /**
     * Resolves the preferred concrete touch callback declared on `PhoneStatusBarView`.
     * Prioritizes `onTouchEvent` (Android 17+ / modern AOSP) before falling back to
     * `dispatchTouchEvent` or `onInterceptTouchEvent`.
     *
     * @param clazz Resolved `PhoneStatusBarView` class object.
     * @return Best concrete single-`MotionEvent` touch method, or null if none declared.
     */
    internal fun resolveStatusBarTouchMethod(clazz: Class<*>): Method? {
        val preferredNames = listOf("onTouchEvent", "dispatchTouchEvent", "onInterceptTouchEvent")
        for (name in preferredNames) {
            val match = clazz.declaredMethods.find { m ->
                m.name == name &&
                    !Modifier.isAbstract(m.modifiers) &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == MotionEvent::class.java
            }
            if (match != null) return match
        }
        return null
    }

    private fun applySystemUIHooks(module: XposedModule, classLoader: ClassLoader) {
        val keyguardInputCandidates = listOf(
            "com.android.keyguard.KeyguardAbsKeyInputViewController",
            "com.android.keyguard.KeyguardInputViewController",
        )
        val health = FeatureHealthGuard.handleFor(name)
        var keyguardInputHooked = false
        for (className in keyguardInputCandidates) {
            runCatching {
                val ctrlClass = classLoader.loadClass(className)
                ctrlClass.declaredMethods.find {
                    it.name == "onUserInput" && !Modifier.isAbstract(it.modifiers)
                }?.let { m ->
                    module.hookBeforeGuarded(m, health) { _ ->
                        lastUnlockInteractionTime = SystemClock.uptimeMillis()
                    }
                    keyguardInputHooked = true
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Keyguard input controller absent: $className")
                } else {
                    Logger.e(TAG, "Error", "Failed to hook $className for interaction monitoring", e)
                }
            }
            if (keyguardInputHooked) break
        }

        runCatching {
            val managerClass = classLoader.loadClass("com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager")
            cachedBouncerQueryMethod = managerClass.declaredMethods.firstOrNull { m ->
                (m.name == "primaryBouncerIsShowing" || m.name == "isBouncerShowing") &&
                    m.parameterTypes.isEmpty() &&
                    !Modifier.isAbstract(m.modifiers) &&
                    (m.returnType == Boolean::class.javaPrimitiveType || m.returnType == Boolean::class.java)
            }?.apply { isAccessible = true }

            managerClass.declaredMethods.filter {
                it.name == "showPrimaryBouncer" && !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookBeforeGuarded(m, health) { chain ->
                    chain.thisObject?.let { keyguardViewManagerRef = java.lang.ref.WeakReference(it) }
                    isBouncerShowing = true
                }
            }
            managerClass.declaredMethods.filter {
                it.name == "reset" && !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookBeforeGuarded(m, health) { chain ->
                    chain.thisObject?.let { keyguardViewManagerRef = java.lang.ref.WeakReference(it) }
                    if ((chain.args.firstOrNull() as? Boolean) != false) {
                        isBouncerShowing = false
                    }
                }
            }
            managerClass.declaredMethods.filter {
                (it.name == "hidePrimaryBouncer" || it.name == "hideBouncer" || it.name == "hide") &&
                    !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookBeforeGuarded(m, health) { chain ->
                    chain.thisObject?.let { keyguardViewManagerRef = java.lang.ref.WeakReference(it) }
                    isBouncerShowing = false
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "StatusBarKeyguardViewManager not present on this build")
            } else {
                Logger.e(TAG, "Error", "Failed to hook StatusBarKeyguardViewManager for Bouncer visibility", e)
            }
        }

        runCatching {
            val sbClass = classLoader.loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarView")
            val touchMethod = resolveStatusBarTouchMethod(sbClass)
            if (touchMethod != null) {
                module.hookInterceptGuarded(touchMethod, health) { chain ->
                    if (isDtStatusbarEnabled) {
                        val event = chain.args.firstOrNull { it is MotionEvent } as? MotionEvent
                        val view = chain.thisObject as? View
                        if (event != null && view != null && processTouch(event, view, false)) {
                            return@hookInterceptGuarded true
                        }
                    }
                    HookProceed
                }
                Logger.i(TAG, "Applied", "Hooked PhoneStatusBarView#${touchMethod.name} for Status Bar DT2S")
            } else {
                Logger.w(TAG, "Error", "No suitable touch method found on PhoneStatusBarView for Status Bar DT2S")
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "PhoneStatusBarView absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook PhoneStatusBarView for double tap", e)
            }
        }

        runCatching {
            val pulsingClass = classLoader.loadClass("com.android.systemui.shade.PulsingGestureListener")
            val stateControllerClass = classLoader.loadClass("com.android.systemui.plugins.statusbar.StatusBarStateController")

            val controllerField = pulsingClass.getDeclaredField("statusBarStateController").apply { isAccessible = true }
            val isDozingMethod = stateControllerClass.getMethod("isDozing")

            pulsingClass.declaredMethods.find { it.name == "onDoubleTapEvent" && it.parameterTypes.isEmpty() }?.let { m ->
                module.hookInterceptGuarded(m, health) { chain ->
                    if (isDtLockscreenEnabled) {
                        val listener = chain.thisObject
                        val controller = controllerField.get(listener)
                        val isDozing = isDozingMethod.invoke(controller) as Boolean

                        val ctx = ProcessRuntime.currentContext ?: ProcessRuntime.getSystemContextFallback(classLoader)
                        val powerManager = ctx?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        val isInteractive = powerManager?.isInteractive ?: false
                        val isUserTyping = (SystemClock.uptimeMillis() - lastUnlockInteractionTime) < 2000
                        val isRecentlyWoken = (SystemClock.uptimeMillis() - lastWakeTime) < 500
                        val bouncerActive = isBouncerCurrentlyShowing()

                        if (isInteractive && !isDozing && !bouncerActive && !isUserTyping && !isRecentlyWoken) {
                            Logger.i(TAG, "Success", "DT2S triggered on Lockscreen")
                            triggerSleep(ctx)
                            return@hookInterceptGuarded true
                        }
                    }
                    HookProceed
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "PulsingGestureListener absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook PulsingGestureListener for lockscreen double tap", e)
            }
        }
    }

    private fun isBouncerCurrentlyShowing(): Boolean {
        val manager = keyguardViewManagerRef?.get()
        val queryMethod = cachedBouncerQueryMethod
        if (manager != null && queryMethod != null) {
            runCatching {
                return queryMethod.invoke(manager) as? Boolean ?: isBouncerShowing
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Live bouncer query failed, using tracked state: ${e.message}")
            }
        }
        return isBouncerShowing
    }

    private fun applyLauncherHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(name)
        runCatching {
            val wsClass = classLoader.loadClass("com.android.launcher3.Workspace")
            val touchMethod = resolveLauncherTouchMethod(wsClass)
            if (touchMethod != null) {
                module.hookInterceptGuarded(touchMethod, health) { chain ->
                    if (isDtLauncherEnabled) {
                        val ev = chain.args.getOrNull(0) as? MotionEvent
                        val view = chain.thisObject as? View
                        if (view != null && wsClass.isInstance(view) && ev != null && processTouch(ev, view, true)) {
                            return@hookInterceptGuarded true
                        }
                    }
                    HookProceed
                }
                Logger.i(TAG, "Applied", "Hooked ${touchMethod.declaringClass.simpleName}#${touchMethod.name} for Launcher DT2S")
            } else {
                Logger.w(TAG, "Error", "No suitable onTouchEvent method found on Workspace hierarchy for Launcher DT2S")
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Launcher Workspace class absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook Launcher Workspace for double tap", e)
            }
        }
    }

    private fun processTouch(ev: MotionEvent, view: View, isLauncher: Boolean): Boolean {
        ProcessRuntime.notifyContextAvailable(view.context)
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                clearPendingTap()
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (lastDownTime > 0L) {
                    val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
                    if (isDragExceeded(ev.rawX - lastDownX, ev.rawY - lastDownY, slop)) {
                        clearPendingTap()
                    }
                }
                return false
            }
            MotionEvent.ACTION_UP -> {
                if (lastDownTime > 0L) {
                    val maxHoldMs = minOf(
                        MAX_TAP_HOLD_MS,
                        ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(100L),
                    )
                    if (isHoldExceeded(ev.eventTime - ev.downTime, maxHoldMs)) {
                        clearPendingTap()
                    }
                }
                return false
            }
            MotionEvent.ACTION_DOWN -> {
                val now = SystemClock.uptimeMillis()
                val viewConfig = ViewConfiguration.get(view.context)
                val maxDoubleTapDistance = max(
                    viewConfig.scaledDoubleTapSlop.toFloat(),
                    viewConfig.scaledTouchSlop * 3f,
                )
                if (evaluateDoubleTapDown(ev.downTime, now, ev.rawX, ev.rawY, maxDoubleTapDistance)) {
                    if (isLauncher) {
                        Logger.i(TAG, "Running", "Sending sleep request from Launcher")
                        BroadcastSender.sendSleepRequest(view.context)
                    } else {
                        Logger.i(TAG, "Success", "DT2S triggered on Status Bar")
                        triggerSleep(view.context)
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun triggerSleep(context: Context?) {
        val ctx = context ?: return
        runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) return
            val goToSleep = cachedGoToSleepMethod
                ?: pm.javaClass.getMethod("goToSleep", Long::class.javaPrimitiveType).also {
                    cachedGoToSleepMethod = it
                }
            goToSleep.invoke(pm, SystemClock.uptimeMillis())
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to invoke PowerManager.goToSleep", e)
        }
    }
}
