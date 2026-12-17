@file:Suppress("DiscouragedPrivateApi", "PrivateApi")

package io.github.hohojia886.pixeltweaks.core.ui

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.hookBefore
import io.github.libxposed.api.XposedModule

/**
 * Centralized helper for status bar theme tint interception and dispatching.
 *
 * Hooks SystemUI `Clock` and `DarkIconDispatcher` to detect dark/light status bar theme transitions
 * and notifies registered observers (`BatteryPercentHook`, `NetworkTrafficHook`) in real time.
 */
object StatusBarTintManager {

    private const val TAG = "Interface"
    @Volatile private var _currentTint = Color.WHITE
    val currentTint: Int get() = _currentTint
    @Volatile private var isHooked = false

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(tint: Int) -> Unit>()
    private val uiHandler = Handler(Looper.getMainLooper())

    /**
     * Registers an observer lambda to receive status bar theme tint updates.
     * Hooks SystemUI `Clock` and `DarkIconDispatcher` on first registration call.
     *
     * @param module Active libxposed [XposedModule] instance.
     * @param classLoader Target process [ClassLoader].
     * @param onTintChanged Callback lambda invoked with the new integer ARGB color when tint updates.
     */
    @Synchronized
    fun register(module: XposedModule, classLoader: ClassLoader, onTintChanged: (tint: Int) -> Unit) {
        if (!listeners.contains(onTintChanged)) {
            listeners.add(onTintChanged)
        }

        uiHandler.post { onTintChanged(currentTint) }

        if (isHooked) return

        runCatching {
            val clockClass = classLoader.loadClass("com.android.systemui.statusbar.policy.Clock")

            clockClass.declaredMethods
                .filter { it.name == "setTextColor" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType }
                .forEach { method ->
                    module.hookBefore(method) { chain ->
                        val color = chain.args.getOrNull(0) as? Int
                        if (color != null && color != 0) {
                            notifyTintChanged(color)
                        }
                    }
                }

            val onAttachedMethod = clockClass.declaredMethods.find { it.name == "onAttachedToWindow" }
            if (onAttachedMethod != null) {
                module.hookBefore(onAttachedMethod) { chain ->
                    val clock = chain.thisObject as? TextView
                    if (clock != null && clock.currentTextColor != 0) {
                        notifyTintChanged(clock.currentTextColor)
                    }
                }
            }

            clockClass.declaredMethods.filter { it.name == "onDarkChanged" }.forEach { method ->
                module.hookBefore(method) { chain ->
                    val lastArg = chain.args.lastOrNull() as? Int
                    if (lastArg != null && lastArg != 0) {
                        notifyTintChanged(lastArg)
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Clock class unavailable in current ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook Clock for status bar tint", e)
            }
        }

        val dispatcherClasses = listOf(
            "com.android.systemui.plugins.DarkIconDispatcher",
            "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl",
        )

        for (clsName in dispatcherClasses) {
            runCatching {
                val dispatcherClass = classLoader.loadClass(clsName)
                dispatcherClass.declaredMethods
                    .filter { it.name == "applyDark" && !java.lang.reflect.Modifier.isAbstract(it.modifiers) }
                    .forEach { method ->
                    module.hookBefore(method) { chain ->
                        if (chain.args.size >= 3) {
                            val tint = chain.args[2] as? Int
                            if (tint != null && tint != 0) {
                                notifyTintChanged(tint)
                            }
                        }
                    }
                }
                Logger.i(TAG, "Success", "StatusBarTintManager hooked $clsName successfully")
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "DarkIconDispatcher candidate absent: $clsName")
                } else {
                    Logger.e(TAG, "Error", "Failed hooking $clsName for tint updates", e)
                }
            }
        }

        isHooked = true
    }

    private fun notifyTintChanged(tint: Int) {
        if (_currentTint == tint) return
        _currentTint = tint
        uiHandler.post {
            val current = _currentTint
            for (callback in listeners) {
                runCatching { callback(current) }.onFailure { e ->
                    Logger.e(TAG, "Error", "StatusBarTintManager observer callback failed", e)
                }
            }
        }
    }

    /** Clears registered tint observers and resets cached tint for deterministic unit tests. */
    internal fun resetForTest() {
        listeners.clear()
        _currentTint = Color.WHITE
        isHooked = false
    }
}
