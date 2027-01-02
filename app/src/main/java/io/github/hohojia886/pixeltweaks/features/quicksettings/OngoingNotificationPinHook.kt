package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterTransformGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.safeDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Prevents ongoing notifications from being accidentally swiped away in SystemUI.
 *
 * Hooks `StatusBarNotification#isNonDismissable()` and returns `true` for ongoing notifications
 * while enabled, preserving native non-dismissable flags untouched. Also hooks
 * `DismissibilityCoordinator` registration on `NotifPipeline` / `ShadeListBuilder` under an
 * isolated health circuit so live toggles re-evaluate cached dismissibility immediately.
 */
object OngoingNotificationPinHook : FeatureHook {

    override val name = "OngoingNotificationPin"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "Interface"
    internal const val CIRCUIT_REFRESH = "OngoingNotificationPin-Refresh"
    private const val DISMISSIBILITY_COORDINATOR_CLASS =
        "com.android.systemui.statusbar.notification.collection.coordinator.DismissibilityCoordinator"
    private const val NOTIF_PIPELINE_CLASS =
        "com.android.systemui.statusbar.notification.collection.NotifPipeline"
    private const val SHADE_LIST_BUILDER_CLASS =
        "com.android.systemui.statusbar.notification.collection.ShadeListBuilder"

    private val isHooked = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { refreshDismissibilityNow() }
    private val inDismissibilityAttach = ThreadLocal<Boolean>()
    private val hookedListenerClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    @Volatile
    internal var isEnabled: Boolean = false

    @Volatile private var dismissibilityListenerRef: WeakReference<Any>? = null
    @Volatile private var onBeforeRenderListMethod: Method? = null
    @Volatile private var shadeListBuilderRef: WeakReference<Any>? = null
    @Volatile private var lastEntriesRef: WeakReference<List<*>>? = null

    /**
     * Installs the guarded post-proceed transformer on `StatusBarNotification#isNonDismissable()`
     * and the fail-soft live dismissibility refresh hooks inside SystemUI.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "OngoingNotificationPinHook already installed in ${ctx.packageName}")
            return
        }

        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Started", "Initializing OngoingNotificationPinHook (enabled=$isEnabled)")

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)) {
            handleSettingsUpdate(ctx.settings)
        }
        ctx.runtime.onContextReady {
            handleSettingsUpdate(ctx.settings)
        }

        val method = findMethod(StatusBarNotification::class.java, "isNonDismissable")
        if (method == null) {
            Logger.d(TAG, "Probe", "StatusBarNotification#isNonDismissable absent on this firmware")
            return
        }

        val health = FeatureHealthGuard.handleFor(name)
        ctx.module.hookAfterTransformGuarded(method, health) { chain, result ->
            evaluateNonDismissable(chain.thisObject, result)
        }
        Logger.i(TAG, "Active", "Hooked StatusBarNotification#isNonDismissable")

        installDismissibilityRefreshHooks(ctx.module, ctx.classLoader)
    }

    /** Processes live preference updates and refreshes cached notification dismissibility on change. */
    internal fun handleSettingsUpdate(settings: ModuleSettings) {
        val prev = isEnabled
        applySettingsSnapshot(settings)
        if (prev == isEnabled) return
        Logger.i(TAG, "Sync", "Setting [enable_pin_ongoing_notifications] updated to $isEnabled")
        scheduleDismissibilityRefresh()
    }

    /**
     * Evaluates whether an ongoing notification should be reported as non-dismissable.
     *
     * @param thisObject Receiver instance passed to `isNonDismissable()`.
     * @param originalResult Return value produced by the original framework method.
     * @return `true` when enabled for an ongoing [StatusBarNotification], otherwise [originalResult].
     */
    internal fun evaluateNonDismissable(thisObject: Any?, originalResult: Any?): Any? {
        if (!isEnabled || originalResult == true) return originalResult
        val sbn = thisObject as? StatusBarNotification ?: return originalResult
        return if (sbn.isOngoing) true else originalResult
    }

    /** Re-runs SystemUI's `DismissibilityCoordinator` listener so cached keys reflect [isEnabled]. */
    internal fun refreshDismissibilityNow(): Boolean {
        val listener = dismissibilityListenerRef?.get() ?: return false
        val method = onBeforeRenderListMethod ?: return false
        val entries = resolveCurrentEntries() ?: return false
        return runCatching {
            method.invoke(listener, entries)
            Logger.i(TAG, "Active", "Refreshed notification dismissibility for ${entries.size} entries (enabled=$isEnabled)")
            true
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed refreshing notification dismissibility", e)
        }.getOrDefault(false)
    }

    /** Resolves the current shade notification list from `ShadeListBuilder`, falling back to the last seen list. */
    internal fun resolveCurrentEntries(): List<*>? {
        shadeListBuilderRef?.get()?.let { builder ->
            val fromGetter = runCatching {
                findMethod(builder.javaClass, "getShadeList")?.invoke(builder) as? List<*>
            }.getOrNull()
            if (fromGetter != null) return fromGetter

            val fromField = runCatching {
                findField(builder.javaClass, "mReadOnlyNotifList")?.get(builder) as? List<*>
            }.getOrNull()
            if (fromField != null) return fromField
        }
        return lastEntriesRef?.get()
    }

    /** Updates volatile state directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
    }

    /** Injects dismissibility refresh handles for deterministic unit testing. */
    internal fun setDismissibilityRefreshHandlesForTest(
        listener: Any?,
        method: Method?,
        shadeListBuilder: Any? = null,
        entries: List<*>? = null,
    ) {
        dismissibilityListenerRef = listener?.let { WeakReference(it) }
        onBeforeRenderListMethod = method?.apply { isAccessible = true }
        shadeListBuilderRef = shadeListBuilder?.let { WeakReference(it) }
        lastEntriesRef = entries?.let { WeakReference(it) }
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        mainHandler.removeCallbacks(refreshRunnable)
        inDismissibilityAttach.remove()
        isHooked.set(false)
        isEnabled = false
        hookedListenerClasses.clear()
        dismissibilityListenerRef = null
        onBeforeRenderListMethod = null
        shadeListBuilderRef = null
        lastEntriesRef = null
    }

    private fun scheduleDismissibilityRefresh() {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
    }

    private fun installDismissibilityRefreshHooks(module: XposedModule, classLoader: ClassLoader) {
        val refreshHealth = FeatureHealthGuard.handleFor(CIRCUIT_REFRESH)

        val coordinatorClass = loadOptionalClass(classLoader, DISMISSIBILITY_COORDINATOR_CLASS)
        coordinatorClass?.declaredMethods?.filter {
            it.name == "attach" && it.parameterCount == 1
        }?.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hook(method).intercept { chain ->
                var marked = false
                if (!refreshHealth.isTripped) {
                    try {
                        inDismissibilityAttach.set(true)
                        marked = true
                        chain.args.firstOrNull()?.let { pipeline ->
                            findField(pipeline.javaClass, "mShadeListBuilder")?.get(pipeline)?.let { builder ->
                                shadeListBuilderRef = WeakReference(builder)
                            }
                        }
                        refreshHealth.recordSuccess()
                    } catch (e: VirtualMachineError) {
                        throw e
                    } catch (t: Throwable) {
                        refreshHealth.recordFailure(t, "DismissibilityCoordinator#attach")
                    }
                }
                try {
                    chain.proceed()
                } finally {
                    if (marked) {
                        inDismissibilityAttach.remove()
                    }
                }
            }
        }

        for (targetClassName in listOf(NOTIF_PIPELINE_CLASS, SHADE_LIST_BUILDER_CLASS)) {
            val targetClass = loadOptionalClass(classLoader, targetClassName) ?: continue
            targetClass.declaredMethods.filter {
                it.name == "addOnBeforeRenderListListener" && it.parameterCount == 1
            }.forEach { method ->
                module.hookBeforeGuarded(method, refreshHealth) { chain ->
                    if (chain.thisObject?.javaClass?.name == SHADE_LIST_BUILDER_CLASS) {
                        shadeListBuilderRef = WeakReference(chain.thisObject)
                    }
                    val listener = chain.args.firstOrNull() ?: return@hookBeforeGuarded
                    if (inDismissibilityAttach.get() == true ||
                        listener.javaClass.name.contains("DismissibilityCoordinator")
                    ) {
                        registerDismissibilityListener(module, listener, refreshHealth)
                    }
                }
            }
        }
    }

    private fun registerDismissibilityListener(
        module: XposedModule,
        listener: Any,
        refreshHealth: FeatureCircuitHandle,
    ) {
        dismissibilityListenerRef = WeakReference(listener)
        val listenerClass = listener.javaClass
        val method = findOnBeforeRenderListMethod(listenerClass) ?: return
        onBeforeRenderListMethod = method
        if (hookedListenerClasses.add(listenerClass)) {
            module.hookBeforeGuarded(method, refreshHealth) { cbChain ->
                cbChain.thisObject?.let { dismissibilityListenerRef = WeakReference(it) }
                (cbChain.args.firstOrNull() as? List<*>)?.let { entries ->
                    lastEntriesRef = WeakReference(entries)
                }
            }
            Logger.i(TAG, "Active", "Hooked DismissibilityCoordinator listener ${listenerClass.name}#onBeforeRenderList")
        }
    }

    private fun findOnBeforeRenderListMethod(clazz: Class<*>): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            val match = current.declaredMethods.firstOrNull {
                it.name == "onBeforeRenderList" && it.parameterCount == 1
            }
            if (match != null) {
                match.isAccessible = true
                return match
            }
            current = current.superclass
        }
        return null
    }

    private fun loadOptionalClass(classLoader: ClassLoader, name: String): Class<*>? = runCatching {
        classLoader.loadClass(name)
    }.onFailure { e ->
        if (e is ClassNotFoundException) {
            Logger.d(TAG, "Probe", "Optional notification class absent: $name")
        } else {
            Logger.e(TAG, "Error", "Failed loading optional notification class: $name", e)
        }
    }.getOrNull()
}
