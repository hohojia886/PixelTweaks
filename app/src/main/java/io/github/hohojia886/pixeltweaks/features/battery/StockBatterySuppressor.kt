@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi", "UsePropertyAccessSyntax")

package io.github.hohojia886.pixeltweaks.features.battery

import android.os.Handler
import android.view.View
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.ComposeRecompositionBridge
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookModifyArgsGuarded
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Installs and manages Xposed hooks responsible for hiding the stock SystemUI battery icon
 * on Android 17 CP3A/CP4A Compose-based status bar architectures.
 *
 * Intercepts `UnifiedBatteryKt` compositions with reactive recomposition via [ComposeRecompositionBridge],
 * ViewModel visibility getters, and bindable status bar icon views, while preserving native
 * Quick Settings Shade Header battery rendering (`BatteryWithEstimateKt` / `ShadeHeaderKt`).
 *
 * @param logTag Logger subsystem tag.
 * @param mainHandler Main-looper [Handler] for safe View visibility synchronization.
 * @param composeBridge Reflective Compose recomposition bridge for reactive updates.
 * @param isEnabledProvider Supplies whether status bar battery percentage replacement is enabled.
 * @param onComposeFrameSync Callback invoked inside Compose's `UnifiedBattery` pass for atomic View sync.
 * @param featureName Stable feature name used to share a [FeatureHealthGuard] circuit handle.
 */
internal class StockBatterySuppressor(
    private val logTag: String,
    private val mainHandler: Handler,
    private val composeBridge: ComposeRecompositionBridge,
    private val isEnabledProvider: () -> Boolean,
    private val onComposeFrameSync: () -> Unit,
    private val featureName: String = "BatteryPercent",
) {

    private val health: FeatureCircuitHandle
        get() = FeatureHealthGuard.handleFor(featureName)

    private val stockBatteryViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val trackedBindableBatteryViews = Collections.synchronizedList(mutableListOf<WeakReference<View>>())
    private val shadeHeaderCompositionDepth = ThreadLocal.withInitial { 0 }
    private val shadeHeaderBatteryViewModels = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Any, Boolean>()))

    /**
     * Installs all stock battery suppression hooks across Shade Header bypass, ViewModel,
     * bindable status bar icon views, and `UnifiedBatteryKt` Compose layers.
     *
     * @param module Active libxposed [XposedModule] instance.
     * @param classLoader SystemUI [ClassLoader].
     */
    fun installHooks(module: XposedModule, classLoader: ClassLoader) {
        applyShadeHeaderBatteryBypassHooks(module, classLoader)
        applyBatteryViewModelHooks(module, classLoader)
        applyBindableIconViewBatteryHooks(module, classLoader)
        applyComposeUnifiedBatteryModifierHooks(module, classLoader)
    }

    internal fun enterShadeHeaderScope(): Int {
        val prev = shadeHeaderCompositionDepth.get() ?: 0
        shadeHeaderCompositionDepth.set(prev + 1)
        return prev
    }

    internal fun exitShadeHeaderScope(prev: Int) {
        if (prev <= 0) {
            shadeHeaderCompositionDepth.remove()
        } else {
            shadeHeaderCompositionDepth.set(prev)
        }
    }

    /**
     * Executes [block] inside a Quick Settings Shade Header composition scope so stock battery rendering
     * is preserved when the notification shade or Quick Tiles panel is pulled down.
     *
     * @param block Composable or hook invocation executed within the Shade Header scope.
     * @return Result returned by [block].
     */
    internal inline fun <T> withShadeHeaderScope(block: () -> T): T {
        val prev = enterShadeHeaderScope()
        return try {
            block()
        } finally {
            exitShadeHeaderScope(prev)
        }
    }

    /**
     * Determines whether stock battery suppression should be bypassed for a Quick Settings Shade Header call.
     *
     * Records [batteryViewModel] whenever invoked inside an active Shade Header composition scope so
     * subsequent standalone Compose recompositions of `UnifiedBattery` (which bypass `BatteryWithEstimate`)
     * continue to be recognized as belonging to Quick Settings rather than the home/keyguard status bar.
     *
     * @param batteryViewModel Optional `BatteryViewModel` instance associated with the current call, or null.
     * @return True if the call belongs to the Quick Settings Shade Header and should not be suppressed.
     */
    internal fun shouldBypassForShadeHeader(batteryViewModel: Any?): Boolean {
        val inScope = (shadeHeaderCompositionDepth.get() ?: 0) > 0
        if (inScope && batteryViewModel != null) {
            shadeHeaderBatteryViewModels.add(batteryViewModel)
        }
        return inScope || (batteryViewModel != null && shadeHeaderBatteryViewModels.contains(batteryViewModel))
    }

    /** Clears tracked Quick Settings Shade Header depth and ViewModel instances for test isolation. */
    internal fun clearShadeHeaderTracking() {
        shadeHeaderCompositionDepth.remove()
        shadeHeaderBatteryViewModels.clear()
    }

    /**
     * Checks whether a method name matches `BatteryWithEstimateKt.BatteryWithEstimate` across Kotlin
     * value-class name mangling suffixes (e.g. `BatteryWithEstimate-FU0evQE`).
     *
     * @param methodName Declared method name to test.
     * @return True if [methodName] represents a `BatteryWithEstimate` composable entry point.
     */
    internal fun isBatteryWithEstimateMethodName(methodName: String): Boolean {
        return methodName == "BatteryWithEstimate" ||
            methodName.startsWith("BatteryWithEstimate-") ||
            methodName.startsWith("BatteryWithEstimate\$")
    }

    /**
     * Checks whether a method name matches `ShadeHeaderKt.BatteryInfo` across Kotlin value-class
     * name mangling suffixes (e.g. `BatteryInfo-FHprtrg`).
     *
     * @param methodName Declared method name to test.
     * @return True if [methodName] represents a ShadeHeader `BatteryInfo` composable entry point.
     */
    internal fun isShadeHeaderBatteryInfoMethodName(methodName: String): Boolean {
        return methodName == "BatteryInfo" ||
            methodName.startsWith("BatteryInfo-") ||
            methodName.startsWith("BatteryInfo\$")
    }

    /**
     * Marks a [View] as a stock battery component so visibility hooks suppress it when enabled.
     *
     * @param view Stock battery view instance to record.
     */
    fun markAsStockBatteryView(view: View) {
        stockBatteryViews[view] = true
    }

    /**
     * Checks whether a [View] has been recorded as a stock battery component.
     *
     * @param view Candidate view to check.
     * @return True if previously marked as a stock battery view.
     */
    fun isStockBatteryView(view: View): Boolean {
        return stockBatteryViews[view] == true
    }

    /**
     * Triggers Compose recomposition and refreshes any tracked bindable stock battery views.
     */
    fun refreshAll() {
        composeBridge.trigger("isEnabled=${isEnabledProvider()}")

        synchronized(trackedBindableBatteryViews) {
            val iterator = trackedBindableBatteryViews.iterator()
            while (iterator.hasNext()) {
                val view = iterator.next().get()
                if (view != null) {
                    applyVisibilityToBindableBatteryView(view)
                } else {
                    iterator.remove()
                }
            }
        }
    }

    /**
     * Intercepts Battery ViewModel visibility getters inside modern Compose pipelines.
     */
    private fun applyBatteryViewModelHooks(module: XposedModule, classLoader: ClassLoader) {
        val candidateClasses = listOf(
            "com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel",
            "com.android.systemui.statusbar.systemstatusicons.battery.ui.viewmodel.BatteryIconViewModel",
            "com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.UnifiedBatteryViewModel",
        )

        candidateClasses.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)
                Logger.i(logTag, "BatteryViewModel", "Probed ViewModel class: $className")

                clazz.declaredMethods.forEach { method ->
                    val mName = method.name
                    val isBool = method.returnType == Boolean::class.javaPrimitiveType || method.returnType == java.lang.Boolean.TYPE
                    if ((mName == "getVisible" || mName == "isVisible" || mName == "isBatteryVisible" || mName == "isBatteryIconVisible") && isBool) {
                        module.hookInterceptGuarded(method, health) { chain ->
                            if (shouldBypassForShadeHeader(chain.thisObject)) {
                                return@hookInterceptGuarded HookProceed
                            }
                            composeBridge.observe(emptyList())
                            if (isEnabledProvider()) false else HookProceed
                        }
                    } else if (mName == "getIcon" || mName == "getBatteryIcon") {
                        module.hookInterceptGuarded(method, health) { chain ->
                            if (shouldBypassForShadeHeader(chain.thisObject)) {
                                return@hookInterceptGuarded HookProceed
                            }
                            composeBridge.observe(emptyList())
                            if (isEnabledProvider()) null else HookProceed
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(logTag, "Probe", "Battery ViewModel class not present on this build: $className")
                } else {
                    Logger.e(logTag, "BatteryViewModel", "Failed to hook $className", e)
                }
            }
        }
    }

    /**
     * Hooks bindable status bar icon views (`SingleBindableStatusBarComposeIconView`, etc.) for
     * standalone battery slot suppression without touching unified multi-icon Compose containers.
     */
    private fun applyBindableIconViewBatteryHooks(module: XposedModule, classLoader: ClassLoader) {
        val classNames = listOf(
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarComposeIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)

                clazz.declaredMethods.filter { it.name == "initView" }.forEach { method ->
                    module.hookAfterGuarded(method, health) { chain, _ ->
                        val view = chain.thisObject as? View ?: return@hookAfterGuarded
                        val slot = chain.args.getOrNull(0)?.toString() ?: ""
                        if (slot == "battery" || slot == "status_bar_battery") {
                            markAsStockBatteryView(view)
                            synchronized(trackedBindableBatteryViews) {
                                if (trackedBindableBatteryViews.none { it.get() == view }) {
                                    trackedBindableBatteryViews.add(WeakReference(view))
                                }
                            }
                            applyVisibilityToBindableBatteryView(view)
                        }
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibleState" }.forEach { method ->
                    module.hookModifyArgsGuarded(method, health) { chain ->
                        val view = chain.thisObject as? View ?: return@hookModifyArgsGuarded null
                        if (isEnabledProvider() && isStockBatteryView(view) && chain.args.isNotEmpty()) {
                            chain.args.toTypedArray().apply {
                                this[0] = 2 // STATE_HIDDEN
                            }
                        } else {
                            null
                        }
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibility" }.forEach { method ->
                    module.hookModifyArgsGuarded(method, health) { chain ->
                        val view = chain.thisObject as? View ?: return@hookModifyArgsGuarded null
                        if (isEnabledProvider() && isStockBatteryView(view) && chain.args.isNotEmpty()) {
                            chain.args.toTypedArray().apply {
                                this[0] = View.GONE
                            }
                        } else {
                            null
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(logTag, "Probe", "Bindable status bar icon class absent: $className")
                } else {
                    Logger.e(logTag, "ComposeBattery", "Failed to hook $className", e)
                }
            }
        }
    }

    /**
     * Marks Quick Settings Shade Header battery compositions (`BatteryWithEstimateKt` and
     * Flexiglass `ShadeHeaderKt.BatteryInfo`) so stock QS battery icons and time estimates remain visible.
     */
    private fun applyShadeHeaderBatteryBypassHooks(module: XposedModule, classLoader: ClassLoader) {
        val targets = listOf(
            "com.android.systemui.statusbar.pipeline.battery.ui.composable.BatteryWithEstimateKt" to ::isBatteryWithEstimateMethodName,
            "com.android.systemui.shade.ui.composable.ShadeHeaderKt" to ::isShadeHeaderBatteryInfoMethodName,
        )

        targets.forEach { (className, matcher) ->
            runCatching {
                val clazz = classLoader.loadClass(className)
                var hookedCount = 0
                clazz.declaredMethods.filter { matcher(it.name) }.forEach { method ->
                    module.hook(method).intercept { chain ->
                        if (health.isTripped) return@intercept chain.proceed()
                        var prevDepth = -1
                        val entered = try {
                            prevDepth = enterShadeHeaderScope()
                            true
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${method.name}#enter")
                            false
                        }
                        try {
                            chain.proceed()
                        } finally {
                            if (entered) {
                                try {
                                    exitShadeHeaderScope(prevDepth)
                                    health.recordSuccess()
                                } catch (e: VirtualMachineError) {
                                    throw e
                                } catch (t: Throwable) {
                                    health.recordFailure(t, "${method.name}#exit")
                                }
                            }
                        }
                    }
                    hookedCount++
                }
                if (hookedCount > 0) {
                    Logger.i(logTag, "ShadeHeader", "Hooked $hookedCount QS Shade Header bypass method(s) in $className")
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(logTag, "Probe", "Shade Header composable class not present on this build: $className")
                } else {
                    Logger.e(logTag, "ShadeHeader", "Failed to hook QS Shade Header bypass in $className", e)
                }
            }
        }
    }

    /**
     * Intercepts `UnifiedBatteryKt` composables to subscribe Compose recomposition and cancel
     * status bar battery rendering when enabled, while bypassing Quick Settings Shade Header scopes.
     */
    private fun applyComposeUnifiedBatteryModifierHooks(module: XposedModule, classLoader: ClassLoader) {
        runCatching {
            val unifiedBatteryKtClass = classLoader.loadClass(
                "com.android.systemui.statusbar.pipeline.battery.ui.composable.UnifiedBatteryKt"
            )
            Logger.i(logTag, "ComposeModifier", "Found UnifiedBatteryKt class")

            val targetNames = setOf(
                "UnifiedBattery",
                "BatteryBody",
                "BatteryCap",
                "BatteryAttribution",
                "BatteryLayout",
            )

            unifiedBatteryKtClass.declaredMethods.filter { method ->
                method.name in targetNames || targetNames.any { method.name == "$it\$default" }
            }.forEach { method ->
                val isUnifiedBatteryEntry = method.name == "UnifiedBattery" || method.name == "UnifiedBattery\$default"
                module.hook(method).intercept { chain ->
                    if (health.isTripped) {
                        return@intercept chain.proceed()
                    }
                    var bypassShade = false
                    var shouldCancel = false
                    try {
                        val candidateVm = if (isUnifiedBatteryEntry) chain.args.getOrNull(0) else null
                        if (shouldBypassForShadeHeader(candidateVm)) {
                            bypassShade = true
                        } else {
                            // Subscribe the enclosing RecomposeScope before branching so both enable and disable
                            // transitions reliably trigger Compose recomposition even without WiFi/VPN activity.
                            composeBridge.observe(chain.args)
                            if (isEnabledProvider()) {
                                // Flip percent TextView visibility inside the same Compose animation frame
                                // so View layout and Compose battery removal commit atomically without bounce.
                                onComposeFrameSync()
                                Logger.i(logTag, "ComposeModifier", "Intercepted & cancelled composition of ${method.name}")
                                shouldCancel = true
                            }
                        }
                        health.recordSuccess()
                    } catch (e: VirtualMachineError) {
                        throw e
                    } catch (t: Throwable) {
                        health.recordFailure(t, "${method.name}#pre")
                    }

                    if (shouldCancel) {
                        return@intercept null
                    }

                    if (bypassShade) {
                        // Keep Shade Header scope active for nested calls even when Compose restarts
                        // UnifiedBattery directly without re-entering BatteryWithEstimate.
                        var prevDepth = -1
                        val entered = try {
                            prevDepth = enterShadeHeaderScope()
                            true
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${method.name}#shadeEnter")
                            false
                        }
                        return@intercept try {
                            chain.proceed()
                        } finally {
                            if (entered) {
                                try {
                                    exitShadeHeaderScope(prevDepth)
                                } catch (e: VirtualMachineError) {
                                    throw e
                                } catch (t: Throwable) {
                                    health.recordFailure(t, "${method.name}#shadeExit")
                                }
                            }
                        }
                    }

                    val result = chain.proceed()
                    try {
                        onComposeFrameSync()
                        health.recordSuccess()
                    } catch (e: VirtualMachineError) {
                        throw e
                    } catch (t: Throwable) {
                        health.recordFailure(t, "${method.name}#post")
                    }
                    result
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(logTag, "Probe", "UnifiedBatteryKt not present in current ClassLoader")
            } else {
                Logger.e(logTag, "ComposeModifier", "UnifiedBatteryKt hook failed", e)
            }
        }
    }

    private fun applyVisibilityToBindableBatteryView(view: View) {
        mainHandler.post {
            runCatching {
                val hide = isEnabledProvider()
                val setVisibleState = runCatching {
                    view.javaClass.getMethod("setVisibleState", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                }.getOrNull()
                if (setVisibleState != null) {
                    setVisibleState.invoke(view, if (hide) 2 else 0, false)
                }
                view.visibility = if (hide) View.GONE else View.VISIBLE
                view.alpha = if (hide) 0f else 1f
                view.requestLayout()
                view.invalidate()
            }.onFailure { e ->
                Logger.e(logTag, "ModernBattery", "Failed applying visibility to bindable battery view", e)
            }
        }
    }
}
