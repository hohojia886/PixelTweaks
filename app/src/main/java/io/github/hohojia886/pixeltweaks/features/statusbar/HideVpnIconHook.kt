@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.statusbar

import android.os.Handler
import android.os.Looper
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
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.safeDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hides the persistent system VPN key icon from the SystemUI status bar on Android 17 CP3A/CP4A.
 *
 * Uses [ComposeRecompositionBridge] across `SystemStatusIconsViewModelImpl` (including its
 * `derivedStateOf` `$$ExternalSyntheticLambda` layers) and `VpnIconViewModel` with isolated
 * [FeatureHealthGuard] handles so toggling the preference applies immediately without network flips
 * or reboots, while never touching third-party notifications such as AdGuard notices.
 */
object HideVpnIconHook : FeatureHook {

    override val name = "HideVpnIcon"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "HideVpn"
    private const val MAX_LAMBDA_PROBE_INDEX = 63
    private const val RAPID_TOGGLE_COALESCE_MS = 50L

    internal const val CIRCUIT_COMPOSE_LIST = "HideVpnIcon-ComposeList"
    internal const val CIRCUIT_COMPOSE_VM = "HideVpnIcon-VpnViewModel"

    private val STRICT_VPN_SLOTS = setOf(
        "vpn",
        "vpn_status",
        "vpn_icon",
        "status_bar_vpn",
    )

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isEnabled = false
    @Volatile internal var composeBridge = ComposeRecompositionBridge(TAG)
    internal var refreshCoalesceDelayMs: Long = RAPID_TOGGLE_COALESCE_MS

    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { performVpnVisibilityRefresh() }
    private val slotExtractorCache = ConcurrentHashMap<Class<*>, (Any) -> String?>()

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
    }

    /**
     * Refreshes [isEnabled] from [settings] and schedules immediate coalesced Compose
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

    /** Clears all cached state, pending runnables, slot extractors, and Compose bridges for test isolation. */
    internal fun resetForTest() {
        mainHandler.removeCallbacks(refreshRunnable)
        refreshCoalesceDelayMs = RAPID_TOGGLE_COALESCE_MS
        isHooked.set(false)
        isEnabled = false
        composeBridge = ComposeRecompositionBridge(TAG)
        slotExtractorCache.clear()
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
     * Identifies whether an entry inside `SystemStatusIconsViewModelImpl.iconViewModels` represents the
     * system VPN status bar icon, caching reflective slot accessors per ViewModel class.
     *
     * @param item Candidate `SystemStatusIconViewModel` element.
     * @return True if the ViewModel corresponds to the system `"vpn"` icon slot.
     */
    internal fun isVpnSystemStatusIconViewModel(item: Any?): Boolean {
        if (item == null) return false
        val itemClass = item.javaClass
        if (itemClass.simpleName == "VpnIconViewModel") return true

        val extractor = slotExtractorCache.getOrPut(itemClass) { buildSlotExtractor(itemClass) }
        return isStrictSystemVpnSlot(extractor(item))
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

    private fun buildSlotExtractor(clazz: Class<*>): (Any) -> String? {
        val method = findMethod(clazz, "getSlotName")
        if (method != null && method.parameterCount == 0) {
            return { instance ->
                runCatching { method.invoke(instance)?.toString() }.getOrNull()
            }
        }
        val field = findField(clazz, "slotName") ?: findField(clazz, "mSlotName")
        if (field != null) {
            return { instance ->
                runCatching { field.get(instance)?.toString() }.getOrNull()
            }
        }
        return { null }
    }

    /**
     * Hooks Android 17 CP3A/CP4A Compose `SystemStatusIconsViewModelImpl` across non-minified methods
     * and R8 synthetic `derivedStateOf` lambdas while reading [composeBridge] inside every evaluation
     * so preference toggles trigger live UI recomposition.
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
        // so ART cannot inline Compose lambdas past our hooks.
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

    private fun updateVpnIconVisibility() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, refreshCoalesceDelayMs)
    }

    private fun performVpnVisibilityRefresh() {
        composeBridge.trigger("isEnabled=$isEnabled")
    }
}
