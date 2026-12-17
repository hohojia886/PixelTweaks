@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.statusbar

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/**
 * Hides the persistent system VPN key icon from the SystemUI status bar on Android 17 CP3A/CP4A.
 *
 * Combines `VpnIconViewModel` Compose suppression, `Settings.Secure` (`icon_blacklist`) updates,
 * `StatusBarIconController` slot hiding, bindable/legacy icon views, `StatusIconContainer` ignored slots,
 * and live status bar hierarchy scanning.
 */
object HideVpnIconHook : FeatureHook {

    override val name = "HideVpnIcon"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "HideVpn"

    @Volatile internal var isEnabled = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val trackedStatusIconContainers = Collections.synchronizedList(mutableListOf<WeakReference<ViewGroup>>())
    private val trackedVpnViews = Collections.synchronizedList(mutableListOf<WeakReference<View>>())
    private val trackedStatusBarViews = Collections.synchronizedList(mutableListOf<WeakReference<ViewGroup>>())
    private val trackedIconControllers = Collections.synchronizedList(mutableListOf<WeakReference<Any>>())
    private val originalLayoutParamMap = Collections.synchronizedMap(WeakHashMap<View, Pair<Int, Int>>())
    private val layoutListenerAttached = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<View, Boolean>()))

    /**
     * Installs VPN hiding hooks inside SystemUI and subscribes to live preference and Context lifecycle events.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        isEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
        Logger.i(TAG, "Init", "Initializing HideVpnIconHook (enabled=$isEnabled)")

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_HIDE_VPN_ICON)) {
            applyUpdatedState(ctx.settings)
        }

        ctx.runtime.onContextReady { appCtx ->
            isEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
            updateVpnIconVisibility(appCtx)
        }

        applyDynamicVpnViewHidingHooks(ctx.module, ctx.classLoader)
        applyComposeVpnHooks(ctx.module, ctx.classLoader)
        applyStatusBarIconControllerVpnHooks(ctx.module, ctx.classLoader)
        applyStatusBarIconViewConstructorHooks(ctx.module, ctx.classLoader)
        applyBindableIconViewVpnHooks(ctx.module, ctx.classLoader)
        applyStatusIconContainerVpnHooks(ctx.module, ctx.classLoader)
    }

    /** Refreshes [isEnabled] from [settings] and schedules visibility update if changed. Exposed for tests. */
    internal fun applyUpdatedState(settings: ModuleSettings) {
        val newEnabled = settings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
        if (newEnabled == isEnabled) return
        isEnabled = newEnabled
        Logger.i(TAG, "Sync", "Setting [enable_hide_vpn_icon] updated to $isEnabled")
        updateVpnIconVisibility(ProcessRuntime.currentContext)
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        isEnabled = false
        trackedStatusIconContainers.clear()
        trackedVpnViews.clear()
        trackedStatusBarViews.clear()
        trackedIconControllers.clear()
        originalLayoutParamMap.clear()
        layoutListenerAttached.clear()
    }

    private fun updateSystemSettingIconBlacklist(context: Context?) {
        val ctx = context ?: ProcessRuntime.currentContext ?: return
        mainHandler.post {
            runCatching {
                val resolver = ctx.contentResolver
                val rawBlacklist = Settings.Secure.getString(resolver, "icon_blacklist") ?: ""
                val slots = rawBlacklist.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()

                val changed = if (isEnabled) {
                    if ("vpn" !in slots) {
                        slots.add("vpn")
                        true
                    } else false
                } else {
                    if ("vpn" in slots) {
                        slots.remove("vpn")
                        true
                    } else false
                }

                if (changed) {
                    val newBlacklist = slots.joinToString(",")
                    Settings.Secure.putString(resolver, "icon_blacklist", newBlacklist)
                    Logger.i(TAG, "Blacklist", "Updated icon_blacklist in Settings.Secure: $newBlacklist")
                }
            }.onFailure { e ->
                Logger.e(TAG, "Blacklist", "Failed to update icon_blacklist in Settings.Secure", e)
            }
        }
    }

    private fun applyDynamicVpnViewHidingHooks(module: XposedModule, classLoader: ClassLoader) {
        val classNames = listOf(
            "com.android.systemui.statusbar.phone.PhoneStatusBarView",
            "com.android.systemui.statusbar.phone.KeyguardStatusBarView",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)
                val onAttachedMethod = clazz.getDeclaredMethod("onAttachedToWindow")
                module.hook(onAttachedMethod).intercept { chain ->
                    runCatching {
                        val root = chain.thisObject as? ViewGroup ?: return@intercept chain.proceed()
                        ProcessRuntime.notifyContextAvailable(root.context)

                        synchronized(trackedStatusBarViews) {
                            if (trackedStatusBarViews.none { it.get() == root }) {
                                trackedStatusBarViews.add(WeakReference(root))
                            }
                        }

                        root.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                            override fun onChildViewAdded(parent: View?, child: View?) {
                                if (child is ViewGroup) {
                                    scanContainerForVpn(child)
                                } else if (child != null && isVpnViewByFeatures(child)) {
                                    trackVpnView(child)
                                }
                            }
                            override fun onChildViewRemoved(parent: View?, child: View?) {}
                        })

                        root.viewTreeObserver.addOnGlobalLayoutListener {
                            scanContainerForVpn(root)
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "DynamicVpn", "Failed during onAttachedToWindow hook", e)
                    }
                    chain.proceed()
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Skipping unavailable status bar view class: $className")
                } else {
                    Logger.e(TAG, "DynamicVpn", "Failed to hook $className for dynamic VPN hiding", e)
                }
            }
        }
    }

    private fun applyComposeVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val className = "com.android.systemui.statusbar.systemstatusicons.vpn.ui.viewmodel.VpnIconViewModel"
        runCatching {
            val clazz = classLoader.loadClass(className)
            Logger.i(TAG, "ComposeVpn", "Found VpnIconViewModel class")

            clazz.declaredMethods.forEach { method ->
                if (method.name == "getVisible" && (method.returnType == Boolean::class.javaPrimitiveType || method.returnType == java.lang.Boolean.TYPE)) {
                    module.hook(method).intercept { chain ->
                        if (isEnabled) return@intercept false
                        chain.proceed()
                    }
                } else if (method.name == "getIcon") {
                    module.hook(method).intercept { chain ->
                        if (isEnabled) return@intercept null
                        chain.proceed()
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
        val classNames = listOf(
            "com.android.systemui.statusbar.phone.ui.StatusBarIconControllerImpl",
            "com.android.systemui.statusbar.phone.StatusBarIconControllerImpl",
            "com.android.systemui.statusbar.phone.StatusBarIconControllerImpl" + '$' + "Factory",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)

                clazz.declaredConstructors.forEach { constructor ->
                    module.hook(constructor).intercept { chain ->
                        val res = chain.proceed()
                        val controller = chain.thisObject
                        if (controller != null) {
                            synchronized(trackedIconControllers) {
                                if (trackedIconControllers.none { it.get() == controller }) {
                                    trackedIconControllers.add(WeakReference(controller))
                                }
                            }
                            if (isEnabled) {
                                forceHideVpnViaController(controller)
                            }
                        }
                        res
                    }
                }

                clazz.declaredMethods.filter { !Modifier.isAbstract(it.modifiers) }.forEach { method ->
                    if (method.name == "setIconVisibility" || method.name == "setIcon" || method.name == "removeAllIconsForSlot" || method.name == "loadIcons") {
                        module.hook(method).intercept { chain ->
                            val slot = chain.args.getOrNull(0)?.toString() ?: ""
                            if (slot.isNotEmpty() && (slot == "vpn" || slot.contains("vpn", ignoreCase = true))) {
                                if (isEnabled && method.name == "setIconVisibility" && chain.args.size >= 2) {
                                    chain.args[1] = false
                                }
                            }
                            chain.proceed()
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Skipping unavailable controller class: $className")
                } else {
                    Logger.e(TAG, "ComposeVpn", "Failed class probe for $className", e)
                }
            }
        }
    }

    private fun forceHideVpnViaController(controller: Any) {
        runCatching {
            val clazz = controller.javaClass
            val setVisibilityMethod = findMethod(clazz, "setIconVisibility", String::class.java, java.lang.Boolean.TYPE)
            if (setVisibilityMethod != null) {
                runCatching {
                    setVisibilityMethod.invoke(controller, "vpn", false)
                }.onFailure { e ->
                    Logger.d(TAG, "Controller", "setIconVisibility invocation skipped: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}")
                }
            }
            val removeAllMethod = findMethod(clazz, "removeAllIconsForSlot", String::class.java)
            if (removeAllMethod != null) {
                runCatching {
                    removeAllMethod.invoke(controller, "vpn")
                }.onFailure { e ->
                    Logger.d(TAG, "Controller", "removeAllIconsForSlot invocation skipped: ${e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName}")
                }
            }
        }.onFailure { e ->
            Logger.e(TAG, "Controller", "Failed to force hide VPN via controller", e)
        }
    }

    private fun applyStatusBarIconViewConstructorHooks(module: XposedModule, classLoader: ClassLoader) {
        runCatching {
            val sbIconViewClass = classLoader.loadClass("com.android.systemui.statusbar.StatusBarIconView")

            sbIconViewClass.declaredConstructors.forEach { constructor ->
                module.hook(constructor).intercept { chain ->
                    val res = chain.proceed()
                    runCatching {
                        val view = chain.thisObject as? View ?: return@runCatching
                        val slot = chain.args.getOrNull(1)?.toString() ?: ""
                        val sbn = chain.args.getOrNull(2) as? StatusBarNotification
                        val pkg = sbn?.packageName ?: ""

                        if (isVpnViewByFeatures(view) || pkg == "com.android.vpndialogs" || (slot.isEmpty() && pkg.contains("vpn", ignoreCase = true))) {
                            trackVpnView(view)
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "StatusBarIconView", "Failed to process constructor arguments", e)
                    }
                    res
                }
            }

            sbIconViewClass.declaredMethods.filter { it.name == "set" || it.name == "setNotification" }.forEach { method ->
                module.hook(method).intercept { chain ->
                    val res = chain.proceed()
                    runCatching {
                        val view = chain.thisObject as? View ?: return@runCatching
                        val sbn = runCatching {
                            val getNotificationMethod = view.javaClass.getMethod("getNotification")
                            getNotificationMethod.invoke(view) as? StatusBarNotification
                        }.getOrNull()
                        val pkg = sbn?.packageName ?: ""

                        if (isVpnViewByFeatures(view) || pkg == "com.android.vpndialogs" || trackedVpnViews.any { it.get() == view }) {
                            trackVpnView(view)
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "StatusBarIconView", "Failed to process set/setNotification arguments", e)
                    }
                    res
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "StatusBarIconView absent in current ClassLoader")
            } else {
                Logger.e(TAG, "StatusBarIconView", "Failed to hook StatusBarIconView class", e)
            }
        }
    }

    private fun isVpnViewByFeatures(view: View): Boolean {
        val slot = runCatching {
            val getSlotMethod = view.javaClass.getMethod("getSlot")
            getSlotMethod.invoke(view)?.toString()
        }.getOrNull()

        val contentDesc = view.contentDescription?.toString() ?: ""
        val tag = view.tag?.toString() ?: ""
        val cName = view.javaClass.name

        val resName = runCatching {
            if (view.id != View.NO_ID && view.context != null) {
                view.context.resources.getResourceEntryName(view.id)
            } else ""
        }.getOrDefault("")

        val drawableName = runCatching {
            if (view is ImageView && view.drawable != null) {
                view.drawable.javaClass.name
            } else ""
        }.getOrDefault("")

        return isVpnSlot(slot) ||
            contentDesc.contains("vpn", ignoreCase = true) ||
            tag.contains("vpn", ignoreCase = true) ||
            cName.contains("vpn", ignoreCase = true) ||
            resName.contains("vpn", ignoreCase = true) ||
            drawableName.contains("vpn", ignoreCase = true)
    }

    private fun isVpnSlot(slot: String?): Boolean {
        if (slot == null) return false
        val s = slot.lowercase()
        return s == "vpn" || s == "vpn_status" || s == "vpn_icon" || s == "status_bar_vpn"
    }

    private fun trackVpnView(view: View) {
        synchronized(trackedVpnViews) {
            if (trackedVpnViews.none { it.get() == view }) {
                trackedVpnViews.add(WeakReference(view))
            }
        }
        applyVisibilityToVpnView(view)
    }

    private fun applyVisibilityToVpnView(view: View) {
        mainHandler.post {
            runCatching {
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
                    val setVisibleStateMethod = view.javaClass.getMethod("setVisibleState", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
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
                        if (isEnabled && trackedVpnViews.any { it.get() == v }) {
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
    }

    private fun applyBindableIconViewVpnHooks(module: XposedModule, classLoader: ClassLoader) {
        val classNames = listOf(
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarComposeIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.SingleBindableStatusBarIconView",
            "com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView",
            "com.android.systemui.statusbar.StatusBarIconView",
        )

        classNames.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)

                clazz.declaredMethods.filter { it.name == "initView" }.forEach { method ->
                    module.hook(method).intercept { chain ->
                        val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                        runCatching {
                            if (isVpnViewByFeatures(view)) {
                                trackVpnView(view)
                            }
                        }.onFailure { e ->
                            Logger.e(TAG, "SingleBindableVpn", "Failed to process initView", e)
                        }
                        chain.proceed()
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibleState" }.forEach { method ->
                    module.hook(method).intercept { chain ->
                        val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                        if (isEnabled && chain.args.isNotEmpty()) {
                            if (isVpnViewByFeatures(view) || trackedVpnViews.any { it.get() == view }) {
                                chain.args[0] = 2
                            }
                        }
                        chain.proceed()
                    }
                }

                clazz.declaredMethods.filter { it.name == "setVisibility" }.forEach { method ->
                    module.hook(method).intercept { chain ->
                        val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                        if (isEnabled && chain.args.isNotEmpty()) {
                            if (isVpnViewByFeatures(view) || trackedVpnViews.any { it.get() == view }) {
                                chain.args[0] = View.GONE
                            }
                        }
                        chain.proceed()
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
        val containerNames = listOf(
            "com.android.systemui.statusbar.phone.StatusIconContainer",
            "com.android.systemui.statusbar.phone.NotificationIconContainer",
        )

        containerNames.forEach { className ->
            val containerClass = runCatching {
                classLoader.loadClass(className)
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "IconContainer", "Skipping unavailable container class: $className")
                } else {
                    Logger.e(TAG, "IconContainer", "Failed to load $className for VPN", e)
                }
            }.getOrNull() ?: return@forEach

            val onAttachedMethod = containerClass.declaredMethods.find {
                it.name == "onAttachedToWindow" &&
                    it.parameterTypes.isEmpty() &&
                    !Modifier.isAbstract(it.modifiers)
            }
            if (onAttachedMethod != null) {
                runCatching {
                    module.hook(onAttachedMethod).intercept { chain ->
                        val container = chain.thisObject as? ViewGroup ?: return@intercept chain.proceed()
                        trackAndApplyContainerIgnoredSlots(container)
                        chain.proceed()
                    }
                }.onFailure { e ->
                    Logger.e(TAG, "IconContainer", "Failed to hook $className#onAttachedToWindow", e)
                }
            } else {
                Logger.d(TAG, "IconContainer", "$className does not declare onAttachedToWindow; tracking via constructors")
                runCatching {
                    containerClass.declaredConstructors.forEach { ctor ->
                        module.hook(ctor).intercept { chain ->
                            val res = chain.proceed()
                            val container = chain.thisObject as? ViewGroup
                            if (container != null) {
                                trackAndApplyContainerIgnoredSlots(container)
                            }
                            res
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
                    module.hook(method).intercept { chain ->
                        val container = chain.thisObject as? ViewGroup
                        if (container != null) {
                            trackAndApplyContainerIgnoredSlots(container)
                        }
                        val view = chain.args.getOrNull(0) as? View ?: return@intercept chain.proceed()
                        if (isEnabled && (isVpnViewByFeatures(view) || trackedVpnViews.any { it.get() == view })) {
                            view.visibility = View.GONE
                            view.alpha = 0f
                            val lp = view.layoutParams
                            if (lp != null) {
                                lp.width = 0
                                lp.height = 0
                                view.layoutParams = lp
                            }
                        }
                        chain.proceed()
                    }
                }
            }.onFailure { e ->
                Logger.e(TAG, "IconContainer", "Failed to hook $className view insertion methods for VPN", e)
            }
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

    private fun scanContainerForVpn(root: ViewGroup) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (isVpnViewByFeatures(child)) {
                trackVpnView(child)
            } else if (child is ViewGroup) {
                scanContainerForVpn(child)
            }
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

    private fun updateVpnIconVisibility(context: Context? = null) {
        updateSystemSettingIconBlacklist(context)

        mainHandler.post {
            synchronized(trackedStatusBarViews) {
                val sbIt = trackedStatusBarViews.iterator()
                while (sbIt.hasNext()) {
                    val sbView = sbIt.next().get()
                    if (sbView != null && sbView.isAttachedToWindow) {
                        scanContainerForVpn(sbView)
                        sbView.requestLayout()
                        sbView.invalidate()

                        fun invalidateComposeViews(v: View) {
                            if (v.javaClass.name.contains("AndroidComposeView") || v.javaClass.name.contains("ComposeView")) {
                                v.requestLayout()
                                v.invalidate()
                            }
                            if (v is ViewGroup) {
                                for (i in 0 until v.childCount) {
                                    invalidateComposeViews(v.getChildAt(i) ?: continue)
                                }
                            }
                        }
                        invalidateComposeViews(sbView)
                    } else if (sbView == null) {
                        sbIt.remove()
                    }
                }
            }

            synchronized(trackedVpnViews) {
                val vpnIt = trackedVpnViews.iterator()
                while (vpnIt.hasNext()) {
                    val view = vpnIt.next().get()
                    if (view != null) {
                        applyVisibilityToVpnView(view)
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
                        if (isEnabled) {
                            forceHideVpnViaController(ctrl)
                        }
                    } else {
                        ctrlIt.remove()
                    }
                }
            }
        }
    }
}
