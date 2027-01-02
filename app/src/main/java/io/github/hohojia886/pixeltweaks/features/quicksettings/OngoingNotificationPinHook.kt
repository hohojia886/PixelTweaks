package io.github.hohojia886.pixeltweaks.features.quicksettings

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
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterTransformGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.safeDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Evaluates ongoing notification dismissibility live at swipe/query time so toggling OFF never
 * waits for `ShadeListBuilder.buildList()` or poisons `nonDismissableEntryKeys`.
 */
object OngoingNotificationPinHook : FeatureHook {

    override val name = "OngoingNotificationPin"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "Interface"
    internal const val CIRCUIT_PROVIDER = "OngoingNotificationPin-Provider"

    private const val EXPANDABLE_NOTIFICATION_ROW_CLASS =
        "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow"
    private const val NOTIFICATION_STACK_SCROLL_LAYOUT_CLASS =
        "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout"
    private const val NOTIFICATION_MENU_ROW_CLASS =
        "com.android.systemui.statusbar.notification.row.NotificationMenuRow"
    private const val DISMISSIBILITY_PROVIDER_IMPL_CLASS =
        "com.android.systemui.statusbar.notification.collection.provider.NotificationDismissibilityProviderImpl"
    private const val NOTIF_COLLECTION_CLASS =
        "com.android.systemui.statusbar.notification.collection.NotifCollection"

    private const val MAX_RECURSION_DEPTH = 4
    private val ABSENT = Any()

    private val isHooked = AtomicBoolean(false)

    @Volatile
    internal var isEnabled: Boolean = false

    @Volatile
    private var notifCollectionRef: WeakReference<Any>? = null

    private val zeroArgMethodCache = ConcurrentHashMap<Class<*>, ConcurrentHashMap<String, Any>>()
    private val stringArgMethodCache = ConcurrentHashMap<Class<*>, ConcurrentHashMap<String, Any>>()
    private val fieldCache = ConcurrentHashMap<Class<*>, ConcurrentHashMap<String, Any>>()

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

        val health = FeatureHealthGuard.handleFor(name)
        val rowHooked = installRowDismissibilityHooks(ctx.module, ctx.classLoader, health)
        val providerHooked = installProviderDismissibilityHooks(ctx.module, ctx.classLoader)

        // Fallback only when neither live layer exists; hooking isNonDismissable() otherwise poisons cached keys.
        if (!rowHooked && !providerHooked) {
            val method = findMethod(StatusBarNotification::class.java, "isNonDismissable")
            if (method == null) {
                Logger.d(TAG, "Probe", "StatusBarNotification#isNonDismissable absent on this firmware")
                return
            }
            ctx.module.hookAfterTransformGuarded(method, health) { chain, result ->
                evaluateNonDismissable(chain.thisObject, result)
            }
            Logger.i(TAG, "Active", "Live hooks unavailable; fallback active on StatusBarNotification#isNonDismissable")
        }
    }

    internal fun handleSettingsUpdate(settings: ModuleSettings) {
        val prev = isEnabled
        applySettingsSnapshot(settings)
        if (prev == isEnabled) return
        Logger.i(TAG, "Sync", "Setting [enable_pin_ongoing_notifications] updated to $isEnabled")
    }

    internal fun evaluateRowDismissable(row: Any?, originalResult: Any?): Any? {
        if (!isEnabled || originalResult != true || row == null) return originalResult
        return if (isOngoingRow(row)) false else originalResult
    }

    internal fun evaluateProviderDismissable(target: Any?, originalResult: Any?): Any? {
        if (!isEnabled || originalResult != true) return originalResult
        val key = target as? String ?: return originalResult
        val entry = resolveEntryByKey(key) ?: return originalResult
        return if (isOngoingPipelineEntry(entry)) false else originalResult
    }

    internal fun evaluateNonDismissable(thisObject: Any?, originalResult: Any?): Any? {
        if (!isEnabled || originalResult == true) return originalResult
        val sbn = thisObject as? StatusBarNotification ?: return originalResult
        return if (sbn.isOngoing) true else originalResult
    }

    internal fun isOngoingRow(
        row: Any,
        depth: Int = 0,
        visited: IdentityHashMap<Any, Boolean> = IdentityHashMap(),
    ): Boolean {
        if (depth > MAX_RECURSION_DEPTH || visited.put(row, true) != null) return false

        val adapter = invokeZeroArg(row, "getEntryAdapter") ?: readField(row, "mEntryAdapter")
        if (adapter != null) {
            if ((invokeZeroArg(adapter, "getSbn") as? StatusBarNotification)?.isOngoing == true) {
                return true
            }
            // Required for BundleEntryAdapter where getSbn() is null and children live under entry.
            val backingEntry = invokeZeroArg(adapter, "getEntry") ?: readField(adapter, "entry")
            if (backingEntry != null && isOngoingPipelineEntry(backingEntry, depth + 1, visited)) {
                return true
            }
        }

        val attachedChildren = invokeZeroArg(row, "getAttachedChildren") as? List<*>
        if (attachedChildren != null) {
            for (child in attachedChildren) {
                if (child != null && isOngoingRow(child, depth + 1, visited)) {
                    return true
                }
            }
        }

        return false
    }

    // Traverses downward only so normal sibling notifications inside a group stay dismissable.
    internal fun isOngoingPipelineEntry(
        entry: Any,
        depth: Int = 0,
        visited: IdentityHashMap<Any, Boolean> = IdentityHashMap(),
    ): Boolean {
        if (depth > MAX_RECURSION_DEPTH || visited.put(entry, true) != null) return false
        if (entry is StatusBarNotification) return entry.isOngoing

        val sbn = (invokeZeroArg(entry, "getSbn") ?: readField(entry, "mSbn")) as? StatusBarNotification
        if (sbn?.isOngoing == true) return true

        val summary = invokeZeroArg(entry, "getSummary") ?: readField(entry, "mSummary")
        if (summary != null && isOngoingPipelineEntry(summary, depth + 1, visited)) {
            return true
        }

        val notifChildren = invokeZeroArg(entry, "getAttachedNotifChildren") as? List<*>
        if (notifChildren != null) {
            for (child in notifChildren) {
                if (child != null && isOngoingPipelineEntry(child, depth + 1, visited)) {
                    return true
                }
            }
        }

        val children = invokeZeroArg(entry, "getChildren") as? List<*>
        if (children != null) {
            for (child in children) {
                if (child != null && isOngoingPipelineEntry(child, depth + 1, visited)) {
                    return true
                }
            }
        }

        return false
    }

    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
    }

    internal fun setNotifCollectionForTest(collection: Any?) {
        notifCollectionRef = collection?.let { WeakReference(it) }
    }

    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = false
        notifCollectionRef = null
        zeroArgMethodCache.clear()
        stringArgMethodCache.clear()
        fieldCache.clear()
    }

    private fun installRowDismissibilityHooks(
        module: XposedModule,
        classLoader: ClassLoader,
        health: FeatureCircuitHandle,
    ): Boolean {
        val rowClass = loadOptionalClass(classLoader, EXPANDABLE_NOTIFICATION_ROW_CLASS) ?: return false
        var hookedCount = 0

        val canViewMethod = findMethod(rowClass, "canViewBeDismissed")
        if (canViewMethod != null) {
            module.hookAfterTransformGuarded(canViewMethod, health) { chain, result ->
                evaluateRowDismissable(chain.thisObject, result)
            }
            hookedCount++
            Logger.i(TAG, "Active", "Hooked ExpandableNotificationRow#canViewBeDismissed")
        }

        val canExpandableMethod = findMethod(rowClass, "canExpandableViewBeDismissed")
        if (canExpandableMethod != null) {
            // Prevent ART from inlining canViewBeDismissed() into canExpandableViewBeDismissed().
            module.safeDeoptimize(canExpandableMethod, TAG)
            module.hookAfterTransformGuarded(canExpandableMethod, health) { chain, result ->
                evaluateRowDismissable(chain.thisObject, result)
            }
            hookedCount++
            Logger.i(TAG, "Active", "Hooked ExpandableNotificationRow#canExpandableViewBeDismissed")
        }

        if (hookedCount > 0) {
            loadOptionalClass(classLoader, NOTIFICATION_STACK_SCROLL_LAYOUT_CLASS)
                ?.declaredMethods
                ?.filter { it.name == "canChildBeDismissed" && it.parameterCount == 1 }
                ?.forEach { module.safeDeoptimize(it, TAG) }

            loadOptionalClass(classLoader, NOTIFICATION_MENU_ROW_CLASS)
                ?.declaredMethods
                ?.filter { it.name == "canBeDismissed" && it.parameterCount == 0 }
                ?.forEach { module.safeDeoptimize(it, TAG) }
        }

        return hookedCount > 0
    }

    private fun installProviderDismissibilityHooks(
        module: XposedModule,
        classLoader: ClassLoader,
    ): Boolean {
        val providerHealth = FeatureHealthGuard.handleFor(CIRCUIT_PROVIDER)
        val providerClass = loadOptionalClass(classLoader, DISMISSIBILITY_PROVIDER_IMPL_CLASS) ?: return false
        var hookedCount = 0

        providerClass.declaredMethods
            .filter { it.name == "isDismissable" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java }
            .forEach { method ->
                module.hookAfterTransformGuarded(method, providerHealth) { chain, result ->
                    evaluateProviderDismissable(chain.args.firstOrNull(), result)
                }
                hookedCount++
                Logger.i(TAG, "Active", "Hooked NotificationDismissibilityProviderImpl#isDismissable")
            }

        if (hookedCount > 0) {
            val collectionClass = loadOptionalClass(classLoader, NOTIF_COLLECTION_CLASS)
            collectionClass?.declaredConstructors?.forEach { ctor ->
                module.hookAfterGuarded(ctor, providerHealth) { chain, _ ->
                    chain.thisObject?.let { notifCollectionRef = WeakReference(it) }
                }
            }
            collectionClass?.declaredMethods
                ?.filter { it.name == "attach" && it.parameterCount == 1 }
                ?.forEach { method ->
                    module.hookBeforeGuarded(method, providerHealth) { chain ->
                        chain.thisObject?.let { notifCollectionRef = WeakReference(it) }
                    }
                }
        }

        return hookedCount > 0
    }

    private fun resolveEntryByKey(key: String): Any? {
        val collection = notifCollectionRef?.get() ?: return null
        val fromMethod = invokeStringArg(collection, "getEntry", key)
        if (fromMethod != null) return fromMethod
        return (readField(collection, "mNotificationSet") as? Map<*, *>)?.get(key)
    }

    private fun invokeZeroArg(target: Any, name: String): Any? {
        val clazz = target.javaClass
        val classMap = zeroArgMethodCache.computeIfAbsent(clazz) { ConcurrentHashMap() }
        val cached = classMap.computeIfAbsent(name) {
            findMethod(clazz, name) ?: ABSENT
        }
        if (cached === ABSENT) return null
        return runCatching { (cached as Method).invoke(target) }.getOrNull()
    }

    private fun invokeStringArg(target: Any, name: String, arg: String): Any? {
        val clazz = target.javaClass
        val classMap = stringArgMethodCache.computeIfAbsent(clazz) { ConcurrentHashMap() }
        val cached = classMap.computeIfAbsent(name) {
            findMethod(clazz, name, String::class.java) ?: ABSENT
        }
        if (cached === ABSENT) return null
        return runCatching { (cached as Method).invoke(target, arg) }.getOrNull()
    }

    private fun readField(target: Any, name: String): Any? {
        val clazz = target.javaClass
        val classMap = fieldCache.computeIfAbsent(clazz) { ConcurrentHashMap() }
        val cached = classMap.computeIfAbsent(name) {
            findField(clazz, name) ?: ABSENT
        }
        if (cached === ABSENT) return null
        return runCatching { (cached as Field).get(target) }.getOrNull()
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
