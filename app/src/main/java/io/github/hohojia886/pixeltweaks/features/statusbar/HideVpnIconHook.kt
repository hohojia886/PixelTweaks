@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.statusbar

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.ComposeRecompositionBridge
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookModifyArgsGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.safeDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hides the persistent system VPN key icon from the SystemUI status bar on Android 17 CP3A/CP4A.
 *
 * Uses [ComposeRecompositionBridge] across `SystemStatusIconsViewModelImpl` (including its `derivedStateOf`
 * `$$ExternalSyntheticLambda` and `DerivedSnapshotState` layers) and `VpnIconViewModel` so toggling the
 * preference applies immediately without network flips or reboots. Legacy `StatusBarIconControllerImpl`,
 * `StatusIconContainer`, and bindable views use isolated [FeatureHealthGuard] handles and act strictly on
 * non-notification system `"vpn"` slots so third-party notifications (such as AdGuard conflict notices)
 * are never touched.
 */
object HideVpnIconHook : FeatureHook {

    override val name = "HideVpnIcon"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "HideVpn"
    private const val MAX_LAMBDA_PROBE_INDEX = 63
    private const val RAPID_TOGGLE_COALESCE_MS = 50L

    internal const val CIRCUIT_COMPOSE_LIST = "HideVpnIcon-ComposeList"
    internal const val CIRCUIT_COMPOSE_VM = "HideVpnIcon-VpnViewModel"
    internal const val CIRCUIT_LEGACY_CONTROLLER = "HideVpnIcon-Controller"
    internal const val CIRCUIT_LEGACY_VIEW = "HideVpnIcon-LegacyView"

    private val STRICT_VPN_SLOTS = setOf(
        "vpn",
        "vpn_status",
        "vpn_icon",
        "status_bar_vpn",
    )

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isEnabled = false
    @Volatile internal var lastSystemVpnVisibility: Boolean? = null
    @Volatile internal var composeBridge = ComposeRecompositionBridge(TAG)
    internal var refreshCoalesceDelayMs: Long = RAPID_TOGGLE_COALESCE_MS

    private val mainHandler = Handler(Looper.getMainLooper())
    private val isInternalControllerSync = ThreadLocal.withInitial { false }
    private val refreshRunnable = Runnable { performVpnVisibilityRefresh() }

    private val trackedStatusIconContainers = Collections.synchronizedList(mutableListOf<WeakReference<ViewGroup>>())
    private val trackedVpnViews = Collections.synchronizedList(mutableListOf<WeakReference<View>>())
    private val trackedIconControllers = Collections.synchronizedList(mutableListOf<WeakReference<Any>>())
    private val originalLayoutParamMap = Collections.synchronizedMap(WeakHashMap<View, Pair<Int, Int>>())
    private val layoutListenerAttached = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))

    /**
     * Installs VPN hiding hooks inside SystemUI, initializes the Compose recomposition bridge,
     * and subscribes to live preference and Context lifecycle events.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "HideVpnIconHook already installed in ${ctx.packageName}")
            return
        }
        isEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
        Logger.i(TAG, "Init", "Initializing HideVpnIconHook (enabled=$isEnabled)")

        composeBridge.initialize(ctx.classLoader)

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_HIDE_VPN_ICON)) {
            applyUpdatedState(ctx.settings)
        }

        ctx.runtime.onContextReady {
            isEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
            updateVpnIconVisibility()
        }

        applySystemStatusIconsComposeHooks(ctx.module, ctx.classLoader)
        applyComposeVpnHooks(ctx.module, ctx.classLoader)
        applyStatusBarIconControllerVpnHooks(ctx.module, ctx.classLoader)
        applyBindableIconViewVpnHooks(ctx.module, ctx.classLoader)
        applyStatusIconContainerVpnHooks(ctx.module, ctx.classLoader)
    }

    /**
     * Refreshes [isEnabled] from [settings] and schedules immediate coalesced Compose and View
     * visibility updates when the setting flips. Exposed internally for unit tests.
     *
     * @param settings Current process [ModuleSettings] store.
     */
    internal fun applyUpdatedState(settings: ModuleSettings) {
        val newEnabled = settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
        if (newEnabled == isEnabled) return
        isEnabled = newEnabled
        Logger.i(TAG, "Sync", "Setting [enable_hide_vpn_icon] updated to $isEnabled")
        updateVpnIconVisibility()
    }

    /** Clears all cached state, pending runnables, tracked references, and Compose bridges for test isolation. */
    internal fun resetForTest() {
        mainHandler.removeCallbacks(refreshRunnable)
        refreshCoalesceDelayMs = RAPID_TOGGLE_COALESCE_MS
        isInternalControllerSync.remove()
        isHooked.set(false)
        isEnabled = false
        lastSystemVpnVisibility = null
        composeBridge = ComposeRecompositionBridge(TAG)
        trackedStatusIconContainers.clear()
        trackedVpnViews.clear()
        trackedIconControllers.clear()
        originalLayoutParamMap.clear()
        layoutListenerAttached.clear()
    }

    /**
     * Matches strictly system status bar VPN slot identifiers and rejects arbitrary app strings.
     *
     * @param slot Candidate slot name string.
     * @return True if [slot] identifies the system VPN status bar slot.
     */
    internal fun isStrictSystemVpnSlot(slot: String?): Boolean {
        val normalized = slot?.trim()?.lowercase() ?: return false
        return normalized in STRICT_VPN_SLOTS
    }

    /**
     * Checks whether [view] represents a genuine non-notification system VPN status bar icon.
     * Any view backed by a `StatusBarNotification` (such as AdGuard or third-party VPN notifications)
     * is unconditionally rejected.
     *
     * @param view Candidate status bar icon [View].
     * @return True only if [view] has no notification payload and carries an exact system VPN slot.
     */
    internal fun isStrictSystemVpnView(view: View): Boolean {
        if (hasStatusBarNotification(view)) return false
        val slot = extractViewSlot(view)
        return isStrictSystemVpnSlot(slot)
    }

    /**
     * Identifies whether an entry inside `SystemStatusIconsViewModelImpl.iconViewModels` represents the
     * system VPN status bar icon.
     *
     * @param item Candidate `SystemStatusIconViewModel` element.
     * @return True if the ViewModel corresponds to the system `"vpn"` icon slot.
     */
    internal fun isVpnSystemStatusIconViewModel(item: Any?): Boolean {
        if (item == null) return false

        val slotName = runCatching {
            findMethod(item.javaClass, "getSlotName")?.invoke(item)?.toString()
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading getSlotName() on ${item.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
        if (isStrictSystemVpnSlot(slotName)) return true

        val fieldSlot = runCatching {
            (findField(item.javaClass, "slotName") ?: findField(item.javaClass, "mSlotName"))
                ?.get(item)?.toString()
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading slot field on ${item.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
        if (isStrictSystemVpnSlot(fieldSlot)) return true

        return item.javaClass.simpleName == "VpnIconViewModel"
    }

    /**
     * Filters out system VPN icon view models from [result] when [isEnabled] is true.
     * Returns [result] untouched when disabled, non-list, or when no VPN ViewModel is present.
     *
     * @param result Original value returned by `SystemStatusIconsViewModelImpl.iconViewModels`.
     * @return Filtered immutable list with the system VPN slot omitted, or [result] unchanged.
     */
    internal fun filterVpnFromIconList(result: Any?): Any? {
        if (!isEnabled) return result
        val list = result as? List<*> ?: return result
        if (list.isEmpty()) return result
        if (list.none { isVpnSystemStatusIconViewModel(it) }) return result
        return list.filterNot { isVpnSystemStatusIconViewModel(it) }
    }

    private fun hasStatusBarNotification(view: View): Boolean {
        val fromMethod = runCatching {
            findMethod(view.javaClass, "getNotification")?.invoke(view) != null
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed invoking getNotification on ${view.javaClass.simpleName}: ${e.message}")
        }.getOrDefault(false)
        if (fromMethod) return true

        return runCatching {
            findField(view.javaClass, "mNotification")?.get(view) != null
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading mNotification field on ${view.javaClass.simpleName}: ${e.message}")
        }.getOrDefault(false)
    }

    private fun extractViewSlot(view: View): String? {
        val fromMethod = runCatching {
            findMethod(view.javaClass, "getSlot")?.invoke(view)?.toString()
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed invoking getSlot on ${view.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
        if (!fromMethod.isNullOrBlank()) return fromMethod

        return runCatching {
            findField(view.javaClass, "mSlot")?.get(view)?.toString()
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading mSlot on ${view.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
    }

    /**
     * Hooks Android 17 CP3A/CP4A Compose `SystemStatusIconsViewModelImpl` across non-minified methods,
     * R8 synthetic `derivedStateOf` lambdas, and `DerivedSnapshotState` constructors while reading
     * [composeBridge] inside every evaluation so preference toggles trigger live UI recomposition.
     */
    private fun applySystemStatusIconsComposeHooks(module: XposedModule, classLoader: ClassLoader) {
        val implClassName = "com.android.systemui.statusbar.systemstatusicons.ui.viewmodel.SystemStatusIconsViewModelImpl"
        val implClass = runCatching {
            classLoader.loadClass(implClassName)
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "SystemStatusIconsViewModelImpl absent on this build")
            } else {
                Logger.e(TAG, "ComposeVpn", "Failed loading SystemStatusIconsViewModelImpl", e)
            }
        }.getOrNull() ?: return

        Logger.i(TAG, "ComposeVpn", "Found SystemStatusIconsViewModelImpl class")

        // Deoptimize ViewModel constructors/methods, derivedStateOf helpers, and SystemStatusIconsKt
        // so ART cannot inline Compose lambdas or constructor sites past our hooks.
        implClass.declaredConstructors.forEach { c ->
            module.safeDeoptimize(c, TAG)
        }
        implClass.declaredMethods.filter { !Modifier.isAbstract(it.modifiers) }.forEach { m ->
            module.safeDeoptimize(m, TAG)
        }
        for (derivedHolderName in listOf(
            "androidx.compose.runtime.SnapshotStateKt",
            "androidx.compose.runtime.SnapshotStateKt__DerivedStateKt",
        )) {
            runCatching {
                val derivedClass = classLoader.loadClass(derivedHolderName)
                derivedClass.declaredMethods.filter { it.name == "derivedStateOf" }.forEach { m ->
                    module.safeDeoptimize(m, TAG)
                }
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "$derivedHolderName.derivedStateOf deoptimization skipped: ${e.message}")
            }
        }
        runCatching {
            val composeKtClass = classLoader.loadClass(
                "com.android.systemui.statusbar.systemstatusicons.ui.compose.SystemStatusIconsKt"
            )
            composeKtClass.declaredMethods.filter { !Modifier.isAbstract(it.modifiers) }.forEach { m ->
                module.safeDeoptimize(m, TAG)
            }
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "SystemStatusIconsKt deoptimization skipped: ${e.message}")
        }

        val health = FeatureHealthGuard.handleFor(CIRCUIT_COMPOSE_LIST)
        // Layer A: Non-minified or retained getIconViewModels() method.
        runCatching {
            val getViewModelsMethod = implClass.declaredMethods.find {
                it.name == "getIconViewModels" && it.parameterCount == 0 && !Modifier.isAbstract(it.modifiers)
            }
            if (getViewModelsMethod != null) {
                module.hook(getViewModelsMethod).intercept { chain ->
                    if (!health.isTripped) {
                        try {
                            composeBridge.observe(emptyList())
                            health.recordSuccess()
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "getIconViewModels#pre")
                        }
                    }
                    val rawIcons = chain.proceed()
                    if (!health.isTripped) {
                        try {
                            val filtered = filterVpnFromIconList(rawIcons)
                            health.recordSuccess()
                            return@intercept filtered
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "getIconViewModels#post")
                        }
                    }
                    rawIcons
                }
                Logger.i(TAG, "ComposeVpn", "Hooked SystemStatusIconsViewModelImpl#getIconViewModels")
            }
        }.onFailure { e ->
            Logger.e(TAG, "ComposeVpn", "Failed hooking SystemStatusIconsViewModelImpl#getIconViewModels", e)
        }

        // Layer B: R8 derivedStateOf synthetic lambdas on SystemStatusIconsViewModelImpl.
        var hookedLambdaCount = 0
        for (idx in 0..MAX_LAMBDA_PROBE_INDEX) {
            val lambdaName = "$implClassName\$\$ExternalSyntheticLambda$idx"
            val lambdaClass = runCatching { classLoader.loadClass(lambdaName) }.getOrNull() ?: continue
            val capturesImpl = lambdaClass.declaredFields.any {
                !Modifier.isStatic(it.modifiers) && (it.type == implClass || implClass.isAssignableFrom(it.type))
            }
            if (!capturesImpl && idx != 0) continue

            lambdaClass.declaredMethods.filter {
                it.name == "invoke" && it.parameterCount == 0 && !Modifier.isAbstract(it.modifiers)
            }.forEach { invokeMethod ->
                runCatching {
                    module.hook(invokeMethod).intercept { chain ->
                        if (!health.isTripped) {
                            try {
                                composeBridge.observe(emptyList())
                                health.recordSuccess()
                            } catch (e: VirtualMachineError) {
                                throw e
                            } catch (t: Throwable) {
                                health.recordFailure(t, "lambdaInvoke#pre")
                            }
                        }
                        val rawIcons = chain.proceed()
                        if (!health.isTripped) {
                            try {
                                val filtered = filterVpnFromIconList(rawIcons)
                                health.recordSuccess()
                                return@intercept filtered
                            } catch (e: VirtualMachineError) {
                                throw e
                            } catch (t: Throwable) {
                                health.recordFailure(t, "lambdaInvoke#post")
                            }
                        }
                        rawIcons
                    }
                    hookedLambdaCount++
                }.onFailure { e ->
                    Logger.e(TAG, "ComposeVpn", "Failed hooking $lambdaName#invoke", e)
                }
            }
        }
        if (hookedLambdaCount > 0) {
            Logger.i(TAG, "ComposeVpn", "Hooked $hookedLambdaCount SystemStatusIconsViewModelImpl lambda invoke(s)")
        }

        // Layer C: DerivedSnapshotState constructor proxy wrapping lambdas that capture SystemStatusIconsViewModelImpl.
        runCatching {
            val derivedStateClass = classLoader.loadClass("androidx.compose.runtime.DerivedSnapshotState")
            val function0Class = classLoader.loadClass("kotlin.jvm.functions.Function0")

            derivedStateClass.declaredConstructors.filter {
                it.parameterCount >= 1 && it.parameterTypes[0] == function0Class
            }.forEach { ctor ->
                module.hookModifyArgsGuarded(ctor, health) { chain ->
                    val calculation = chain.args.getOrNull(0)
                    if (calculation != null && isSystemStatusIconsCalculation(calculation, implClass)) {
                        chain.args.toTypedArray().apply {
                            this[0] = wrapDerivedCalculation(classLoader, function0Class, calculation)
                        }
                    } else {
                        null
                    }
                }
            }
            Logger.i(TAG, "ComposeVpn", "Installed DerivedSnapshotState wrapper guard for SystemStatusIconsViewModelImpl")
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "DerivedSnapshotState or Function0 absent in current ClassLoader")
            } else {
                Logger.e(TAG, "ComposeVpn", "Failed hooking DerivedSnapshotState constructors", e)
            }
        }
    }

    private fun isSystemStatusIconsCalculation(calculation: Any, implClass: Class<*>): Boolean {
        val calcClass = calculation.javaClass
        if (Proxy.isProxyClass(calcClass)) return false
        if (calcClass.name.startsWith(implClass.name)) return true

        var current: Class<*>? = calcClass
        while (current != null && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                val value = runCatching {
                    field.isAccessible = true
                    field.get(calculation)
                }.onFailure { e ->
                    Logger.d(TAG, "Probe", "Skipping inaccessible lambda field ${field.name}: ${e.message}")
                }.getOrNull()
                if (value != null && implClass.isInstance(value)) {
                    return true
                }
            }
            current = current.superclass
        }
        return false
    }

    private fun wrapDerivedCalculation(
        classLoader: ClassLoader,
        function0Class: Class<*>,
        delegate: Any,
    ): Any {
        val proxyLoader = function0Class.classLoader ?: classLoader
        return Proxy.newProxyInstance(proxyLoader, arrayOf(function0Class)) { proxy, method, proxyArgs ->
            val noArgs = proxyArgs == null || proxyArgs.isEmpty()
            when {
                method.name == "invoke" && noArgs -> {
                    composeBridge.observe(emptyList())
                    val rawResult = try {
                        method.invoke(delegate)
                    } catch (e: InvocationTargetException) {
                        throw e.targetException ?: e
                    }
                    filterVpnFromIconList(rawResult)
                }
                method.name == "hashCode" && noArgs -> System.identityHashCode(proxy)
                method.name == "toString" && noArgs -> "HideVpnDerivedCalc"
                method.name == "equals" && proxyArgs?.size == 1 -> proxyArgs[0] === proxy
                else -> {
                    try {
                        method.invoke(delegate, *(proxyArgs ?: emptyArray()))
                    } catch (e: InvocationTargetException) {
                        throw e.targetException ?: e
                    }
                }
            }
        }
    }

    private fun applyComposeVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_COMPOSE_VM)
        val className = "com.android.systemui.statusbar.systemstatusicons.vpn.ui.viewmodel.VpnIconViewModel"
        runCatching {
            val clazz = classLoader.loadClass(className)
            Logger.i(TAG, "ComposeVpn", "Found VpnIconViewModel class")

            clazz.declaredMethods.filter { !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                val isBool = method.returnType == Boolean::class.javaPrimitiveType ||
                    method.returnType == java.lang.Boolean.TYPE
                if ((method.name == "getVisible" || method.name == "isVisible") && isBool) {
                    module.hookInterceptGuarded(method, health) {
                        composeBridge.observe(emptyList())
                        if (isEnabled) false else HookProceed
                    }
                } else if (method.name == "getIcon") {
                    module.hookInterceptGuarded(method, health) {
                        composeBridge.observe(emptyList())
                        if (isEnabled) null else HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "VpnIconViewModel absent on this build")
            } else {
                Logger.e(TAG, "ComposeVpn", "Failed to hook VpnIconViewModel", e)
            }
        }
    }

    private fun applyStatusBarIconControllerVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_LEGACY_CONTROLLER)
        val classNames = listOf(
            "com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl",
            "com.android.systemui.statusbar.phone.StatusBarIconControllerImpl",
            "com.android.systemui.statusbar.phone.StatusBarIconControllerImpl\$Factory",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)

                clazz.declaredConstructors.forEach { constructor ->
                    module.hookAfterGuarded(constructor, health) { chain, _ ->
                        val controller = chain.thisObject
                        if (controller != null) {
                            synchronized(trackedIconControllers) {
                                if (trackedIconControllers.none { it.get() == controller }) {
                                    trackedIconControllers.add(WeakReference(controller))
                                }
                            }
                            if (isEnabled) {
                                syncVpnViaController(controller)
                            }
                        }
                    }
                }

                clazz.declaredMethods.filter { !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                    when (method.name) {
                        "setIconVisibility" -> {
                            module.hookModifyArgsGuarded(method, health) { chain ->
                                val slot = chain.args.getOrNull(0)?.toString()
                                if (isStrictSystemVpnSlot(slot)) {
                                    val requestedVisible = chain.args.getOrNull(1) as? Boolean
                                    recordControllerVpnVisibility(slot, requestedVisible)
                                    if (isEnabled && chain.args.size >= 2) {
                                        return@hookModifyArgsGuarded chain.args.toTypedArray().apply {
                                            this[1] = false
                                        }
                                    }
                                }
                                null
                            }
                        }
                        "setIcon" -> {
                            module.hook(method).intercept { chain ->
                                var isVpn = false
                                if (!health.isTripped) {
                                    try {
                                        val slot = chain.args.getOrNull(0)?.toString()
                                        isVpn = isStrictSystemVpnSlot(slot)
                                        if (isVpn && lastSystemVpnVisibility == null) {
                                            lastSystemVpnVisibility = true
                                        }
                                        health.recordSuccess()
                                    } catch (e: VirtualMachineError) {
                                        throw e
                                    } catch (t: Throwable) {
                                        health.recordFailure(t, "${method.name}#pre")
                                    }
                                }
                                val res = chain.proceed()
                                if (!health.isTripped && isVpn && isEnabled) {
                                    try {
                                        val controller = chain.thisObject
                                        if (controller != null) {
                                            syncVpnViaController(controller)
                                        }
                                        health.recordSuccess()
                                    } catch (e: VirtualMachineError) {
                                        throw e
                                    } catch (t: Throwable) {
                                        health.recordFailure(t, "${method.name}#post")
                                    }
                                }
                                res
                            }
                        }
                        "removeAllIconsForSlot", "removeIcon" -> {
                            module.hookBeforeGuarded(method, health) { chain ->
                                val slot = chain.args.getOrNull(0)?.toString()
                                if (isStrictSystemVpnSlot(slot)) {
                                    lastSystemVpnVisibility = false
                                }
                            }
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Skipping unavailable controller class: $className")
                } else {
                    Logger.e(TAG, "Controller", "Failed class probe for $className", e)
                }
            }
        }
    }

    /**
     * Records native controller visibility updates for system VPN slots while ignoring internal
     * calls originating from [syncVpnViaController] so restoring visibility keeps its baseline.
     */
    internal fun recordControllerVpnVisibility(slot: String?, requestedVisible: Boolean?) {
        if (requestedVisible != null && isStrictSystemVpnSlot(slot) && isInternalControllerSync.get() != true) {
            lastSystemVpnVisibility = requestedVisible
        }
    }

    /**
     * Synchronizes system VPN icon visibility against legacy `StatusBarIconControllerImpl` instances
     * under a re-entrancy guard that prevents [recordControllerVpnVisibility] from overwriting
     * [lastSystemVpnVisibility] with PixelTweaks' own override value.
     */
    internal fun syncVpnViaController(controller: Any) {
        val targetVisibility = when {
            isEnabled -> false
            lastSystemVpnVisibility == true -> true
            else -> return
        }
        val setVisibilityMethod = findMethod(
            controller.javaClass,
            "setIconVisibility",
            String::class.java,
            java.lang.Boolean.TYPE,
        ) ?: return

        val prevSync = isInternalControllerSync.get() == true
        isInternalControllerSync.set(true)
        try {
            runCatching {
                setVisibilityMethod.invoke(controller, "vpn", targetVisibility)
            }.onFailure { e ->
                Logger.d(
                    TAG,
                    "Controller",
                    "setIconVisibility(vpn, $targetVisibility) skipped: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}",
                )
            }
        } finally {
            if (prevSync) {
                isInternalControllerSync.set(true)
            } else {
                isInternalControllerSync.remove()
            }
        }
    }

    private fun trackVpnView(view: View) {
        if (!isStrictSystemVpnView(view)) return
        synchronized(trackedVpnViews) {
            if (trackedVpnViews.none { it.get() == view }) {
                trackedVpnViews.add(WeakReference(view))
            }
        }
        applyVisibilityToVpnView(view)
    }

    private fun untrackVpnView(view: View) {
        synchronized(trackedVpnViews) {
            trackedVpnViews.removeAll { it.get() == null || it.get() === view }
        }
    }

    private fun applyVisibilityToVpnView(view: View) {
        mainHandler.post {
            applyVisibilityToVpnViewOnMain(view)
        }
    }

    private fun applyVisibilityToVpnViewOnMain(view: View) {
        runCatching {
            if (!isStrictSystemVpnView(view)) {
                untrackVpnView(view)
                return@runCatching
            }

            val hide = isEnabled
            val lp = view.layoutParams
            if (lp != null) {
                synchronized(originalLayoutParamMap) {
                    if (originalLayoutParamMap[view] == null && lp.width > 0 && lp.height > 0) {
                        originalLayoutParamMap[view] = Pair(lp.width, lp.height)
                    }
                }
            }

            runCatching {
                val setVisibleStateMethod = view.javaClass.getMethod(
                    "setVisibleState",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                )
                setVisibleStateMethod.invoke(view, if (hide) 2 else 0, false)
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "View lacks setVisibleState(int, boolean): ${e.message}")
            }

            view.visibility = if (hide) View.GONE else View.VISIBLE
            view.alpha = if (hide) 0f else 1f

            if (lp != null) {
                if (hide) {
                    lp.width = 0
                    lp.height = 0
                } else {
                    val original = originalLayoutParamMap[view]
                    if (original != null && original.first > 0 && original.second > 0) {
                        lp.width = original.first
                        lp.height = original.second
                    } else {
                        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                }
                view.layoutParams = lp
            }

            if (hide && layoutListenerAttached.add(view)) {
                view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (isEnabled && isStrictSystemVpnView(v)) {
                        if (v.visibility != View.GONE || v.alpha != 0f) {
                            v.visibility = View.GONE
                            v.alpha = 0f
                            val currentLp = v.layoutParams
                            if (currentLp != null && currentLp.width != 0) {
                                currentLp.width = 0
                                currentLp.height = 0
                                v.layoutParams = currentLp
                            }
                        }
                    }
                }
            }

            view.requestLayout()
            view.invalidate()
        }.onFailure { e ->
            Logger.e(TAG, "Visibility", "Failed to apply visibility to VPN view", e)
        }
    }

    private fun applyBindableIconViewVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_LEGACY_VIEW)
        val classNames = listOf(
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarComposeIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView",
            "com.android.systemui.statusbar.StatusBarIconView",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)

                clazz.declaredMethods.filter { it.name == "initView" && !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                    module.hookAfterGuarded(method, health) { chain, _ ->
                        val view = chain.thisObject as? View ?: return@hookAfterGuarded
                        val slot = chain.args.getOrNull(0)?.toString() ?: extractViewSlot(view)
                        if (isStrictSystemVpnSlot(slot) && !hasStatusBarNotification(view)) {
                            synchronized(trackedVpnViews) {
                                if (trackedVpnViews.none { it.get() == view }) {
                                    trackedVpnViews.add(WeakReference(view))
                                }
                            }
                            if (isEnabled) {
                                applyVisibilityToVpnView(view)
                            }
                        }
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibleState" && !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                    module.hookModifyArgsGuarded(method, health) { chain ->
                        val view = chain.thisObject as? View ?: return@hookModifyArgsGuarded null
                        if (isEnabled && chain.args.isNotEmpty() && isStrictSystemVpnView(view)) {
                            return@hookModifyArgsGuarded chain.args.toTypedArray().apply {
                                this[0] = 2
                            }
                        }
                        null
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibility" && !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                    module.hookModifyArgsGuarded(method, health) { chain ->
                        val view = chain.thisObject as? View ?: return@hookModifyArgsGuarded null
                        if (isEnabled && chain.args.isNotEmpty() && isStrictSystemVpnView(view)) {
                            return@hookModifyArgsGuarded chain.args.toTypedArray().apply {
                                this[0] = View.GONE
                            }
                        }
                        null
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Bindable VPN icon class absent: $className")
                } else {
                    Logger.e(TAG, "SingleBindableVpn", "Failed to hook $className for VPN", e)
                }
            }
        }
    }

    private fun applyStatusIconContainerVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_LEGACY_VIEW)
        val className = "com.android.systemui.statusbar.phone.StatusIconContainer"
        val containerClass = runCatching {
            classLoader.loadClass(className)
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "IconContainer", "Skipping unavailable container class: $className")
            } else {
                Logger.e(TAG, "IconContainer", "Failed to load $className for VPN", e)
            }
        }.getOrNull() ?: return

        val onAttachedMethod = containerClass.declaredMethods.find {
            it.name == "onAttachedToWindow" &&
                it.parameterTypes.isEmpty() &&
                !Modifier.isAbstract(it.modifiers)
        }
        if (onAttachedMethod != null) {
            runCatching {
                module.hookBeforeGuarded(onAttachedMethod, health) { chain ->
                    val container = chain.thisObject as? ViewGroup ?: return@hookBeforeGuarded
                    trackAndApplyContainerIgnoredSlots(container)
                }
            }.onFailure { e ->
                Logger.e(TAG, "IconContainer", "Failed to hook $className#onAttachedToWindow", e)
            }
        } else {
            Logger.d(TAG, "IconContainer", "$className does not declare onAttachedToWindow; tracking via constructors")
            runCatching {
                containerClass.declaredConstructors.forEach { ctor ->
                    module.hookAfterGuarded(ctor, health) { chain, _ ->
                        val container = chain.thisObject as? ViewGroup
                        if (container != null) {
                            trackAndApplyContainerIgnoredSlots(container)
                        }
                    }
                }
            }.onFailure { e ->
                Logger.e(TAG, "IconContainer", "Failed to hook $className constructors", e)
            }
        }

        runCatching {
            containerClass.declaredMethods.filter {
                (it.name == "addView" || it.name == "onViewAdded") && !Modifier.isAbstract(it.modifiers)
            }.forEach { method ->
                module.hookBeforeGuarded(method, health) { chain ->
                    val container = chain.thisObject as? ViewGroup
                    if (container != null) {
                        trackAndApplyContainerIgnoredSlots(container)
                    }
                    val view = chain.args.getOrNull(0) as? View ?: return@hookBeforeGuarded
                    if (isStrictSystemVpnView(view)) {
                        trackVpnView(view)
                        if (isEnabled) {
                            view.visibility = View.GONE
                            view.alpha = 0f
                            val lp = view.layoutParams
                            if (lp != null) {
                                lp.width = 0
                                lp.height = 0
                                view.layoutParams = lp
                            }
                        }
                    }
                }
            }
        }.onFailure { e ->
            Logger.e(TAG, "IconContainer", "Failed to hook $className view insertion methods for VPN", e)
        }
    }

    private fun trackAndApplyContainerIgnoredSlots(container: ViewGroup) {
        if (findField(container.javaClass, "mIgnoredSlots") == null) return
        runCatching {
            synchronized(trackedStatusIconContainers) {
                if (trackedStatusIconContainers.none { it.get() == container }) {
                    trackedStatusIconContainers.add(WeakReference(container))
                }
            }
            updateIgnoredSlotsForContainer(container)
        }.onFailure { e ->
            Logger.e(TAG, "IconContainer", "Failed to track container for ignored slots", e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun updateIgnoredSlotsForContainer(container: ViewGroup) {
        val field = findField(container.javaClass, "mIgnoredSlots") ?: return
        runCatching {
            val ignoredSlots = field.get(container) as? MutableCollection<String> ?: return@runCatching

            synchronized(ignoredSlots) {
                if (isEnabled) {
                    if ("vpn" !in ignoredSlots) {
                        ignoredSlots.add("vpn")
                    }
                } else {
                    ignoredSlots.remove("vpn")
                }
            }

            mainHandler.post {
                container.requestLayout()
                container.invalidate()
            }
        }.onFailure { e ->
            Logger.e(TAG, "IconContainer", "Failed to update mIgnoredSlots for VPN", e)
        }
    }

    private fun updateVpnIconVisibility() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, refreshCoalesceDelayMs)
    }

    private fun performVpnVisibilityRefresh() {
        composeBridge.trigger("isEnabled=$isEnabled")

        synchronized(trackedVpnViews) {
            val vpnIt = trackedVpnViews.iterator()
            while (vpnIt.hasNext()) {
                val view = vpnIt.next().get()
                if (view != null && isStrictSystemVpnView(view)) {
                    applyVisibilityToVpnViewOnMain(view)
                } else {
                    vpnIt.remove()
                }
            }
        }

        synchronized(trackedStatusIconContainers) {
            val containerIt = trackedStatusIconContainers.iterator()
            while (containerIt.hasNext()) {
                val container = containerIt.next().get()
                if (container != null) {
                    updateIgnoredSlotsForContainer(container)
                } else {
                    containerIt.remove()
                }
            }
        }

        synchronized(trackedIconControllers) {
            val ctrlIt = trackedIconControllers.iterator()
            while (ctrlIt.hasNext()) {
                val ctrl = ctrlIt.next().get()
                if (ctrl != null) {
                    syncVpnViaController(ctrl)
                } else {
                    ctrlIt.remove()
                }
            }
        }
    }
}
