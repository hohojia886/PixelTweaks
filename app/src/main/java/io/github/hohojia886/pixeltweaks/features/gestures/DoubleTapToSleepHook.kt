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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.hookBefore
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Handles double-tap gestures on status bar, lockscreen, and launcher workspace to turn off the screen.
 * Uses touch distance slop math, `400ms` tap windows, bouncer typing protection, and wake-guard timing.
 */
object DoubleTapToSleepHook : FeatureHook {

    override val name = "DoubleTapToSleep"
    override val targets = setOf(ProcessTarget.SYSTEM_UI, ProcessTarget.LAUNCHER)

    private const val TAG = "DT2S"

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_DT_LAUNCHER,
        PreferenceKeys.ENABLE_DT_LOCKSCREEN,
        PreferenceKeys.ENABLE_DT_STATUSBAR,
    )

    @Volatile internal var isDtLauncherEnabled = true
    @Volatile internal var isDtLockscreenEnabled = true
    @Volatile internal var isDtStatusbarEnabled = true

    @Volatile private var isBouncerShowing = false
    @Volatile private var lastUnlockInteractionTime = 0L
    @Volatile private var lastWakeTime = 0L

    private var lastDownTime = 0L
    private var lastDownX = 0f
    private var lastDownY = 0f

    /**
     * Installs gesture hooks matching the current process (`SystemUI` vs `Launcher`) and binds live settings.
     *
     * @param ctx Active process [HookContext].
     */
    override fun onHook(ctx: HookContext) {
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
                runCatching {
                    val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
                    app.registerReceiver(object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            lastWakeTime = SystemClock.uptimeMillis()
                        }
                    }, filter)
                }.onFailure { e ->
                    Logger.e(TAG, "Error", "Failed to register ACTION_SCREEN_ON receiver", e)
                }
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
        isDtLauncherEnabled = true
        isDtLockscreenEnabled = true
        isDtStatusbarEnabled = true
        isBouncerShowing = false
        lastUnlockInteractionTime = 0L
        lastWakeTime = 0L
        lastDownTime = 0L
        lastDownX = 0f
        lastDownY = 0f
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
        var keyguardInputHooked = false
        for (className in keyguardInputCandidates) {
            runCatching {
                val ctrlClass = classLoader.loadClass(className)
                ctrlClass.declaredMethods.find {
                    it.name == "onUserInput" && !Modifier.isAbstract(it.modifiers)
                }?.let { m ->
                    module.hookBefore(m) { _ ->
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
            managerClass.declaredMethods.find {
                it.name == "showPrimaryBouncer" && !Modifier.isAbstract(it.modifiers)
            }?.let { m ->
                module.hookBefore(m) { _ ->
                    isBouncerShowing = true
                }
            }
            managerClass.declaredMethods.find {
                (it.name == "reset" || it.name == "hideBouncer") && !Modifier.isAbstract(it.modifiers)
            }?.let { m ->
                module.hookBefore(m) { _ ->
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
                module.hook(touchMethod).intercept { chain ->
                    if (isDtStatusbarEnabled) {
                        val event = chain.args.firstOrNull { it is MotionEvent } as? MotionEvent
                        val view = chain.thisObject as? View
                        if (event != null && view != null && processTouch(event, view, false)) {
                            return@intercept true
                        }
                    }
                    chain.proceed()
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
                module.hook(m).intercept { chain ->
                    if (isDtLockscreenEnabled) {
                        val listener = chain.thisObject
                        val controller = controllerField.get(listener)
                        val isDozing = isDozingMethod.invoke(controller) as Boolean

                        val ctx = ProcessRuntime.currentContext ?: ProcessRuntime.getSystemContextFallback(classLoader)
                        val powerManager = ctx?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        val isInteractive = powerManager?.isInteractive ?: false
                        val isUserTyping = (SystemClock.uptimeMillis() - lastUnlockInteractionTime) < 2000
                        val isRecentlyWoken = (SystemClock.uptimeMillis() - lastWakeTime) < 500

                        if (isInteractive && !isDozing && !isBouncerShowing && !isUserTyping && !isRecentlyWoken) {
                            Logger.i(TAG, "Success", "DT2S triggered on Lockscreen")
                            triggerSleep(ctx)
                            return@intercept true
                        }
                    }
                    chain.proceed()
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

    private fun applyLauncherHooks(module: XposedModule, classLoader: ClassLoader) {
        runCatching {
            val wsClass = classLoader.loadClass("com.android.launcher3.Workspace")
            wsClass.declaredMethods.find { it.name == "onInterceptTouchEvent" }?.let { m ->
                module.hook(m).intercept { chain ->
                    if (isDtLauncherEnabled) {
                        val ev = chain.args.getOrNull(0) as? MotionEvent
                        val view = chain.thisObject as? View
                        if (ev != null && view != null && processTouch(ev, view, true)) {
                            return@intercept true
                        }
                    }
                    chain.proceed()
                }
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
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val now = SystemClock.uptimeMillis()
            if ((now - lastWakeTime) < 500) return false

            val x = ev.rawX
            val y = ev.rawY
            val dx = x - lastDownX
            val dy = y - lastDownY
            val distance = sqrt((dx * dx + dy * dy).toDouble())

            val viewConfig = ViewConfiguration.get(view.context)
            val maxDoubleTapDistance = max(
                viewConfig.scaledDoubleTapSlop.toFloat(),
                viewConfig.scaledTouchSlop * 3f,
            )
            if (now - lastDownTime < 400 && distance < maxDoubleTapDistance) {
                lastDownTime = 0
                if (isLauncher) {
                    Logger.i(TAG, "Running", "Sending sleep request from Launcher")
                    BroadcastSender.sendSleepRequest(view.context)
                } else {
                    Logger.i(TAG, "Success", "DT2S triggered on Status Bar")
                    triggerSleep(view.context)
                }
                return true
            }

            lastDownTime = now
            lastDownX = x
            lastDownY = y
        }
        return false
    }

    private fun triggerSleep(context: Context?) {
        val ctx = context ?: return
        runCatching {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isInteractive) return
            val goToSleep = pm.javaClass.getMethod("goToSleep", Long::class.javaPrimitiveType)
            goToSleep.invoke(pm, SystemClock.uptimeMillis())
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to invoke PowerManager.goToSleep", e)
        }
    }
}
