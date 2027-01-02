@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.ComposeRecompositionBridge
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookModifyArgsGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.safeDeoptimize
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adds the native brightness slider to collapsed Quick Settings (QQS) and mounts a Material 3
 * adaptive-brightness toggle beside the slider across Android 17 CP3A/CP4A Compose panels.
 *
 * Covers both `QSFragmentCompose` and `SceneContainer` (`ShadeSceneKt`) rendering paths while
 * sharing the slider element key into expanded QS and yielding cleanly in Split Shade / Tablet Mode.
 * All argument rewrites use immutable-safe copies via [hookModifyArgsGuarded] or explicit
 * post-`try/catch` `chain.proceed(modifiedArgs)` calls, and each subsystem runs under its own
 * [FeatureHealthGuard] handle so QPR signature drift degrades softly without affecting other hooks.
 *
 * Conceptual Compose slot-reordering and brightness-button design inspired by Iconify (DrDisagree),
 * PixelXpert-Next, LineageOS, and PixelInjector.
 */
object QsBrightnessHook : FeatureHook {

    override val name = "QsBrightness"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "QuickSettings"
    internal const val CIRCUIT_QS_FRAGMENT = "QsBrightness-Fragment"
    internal const val CIRCUIT_SCENE_CONTAINER = "QsBrightness-Scene"
    internal const val CIRCUIT_AUTO_BRIGHTNESS = "QsBrightness-AutoButton"

    private const val QS_FRAGMENT_CLASS = "com.android.systemui.qs.composefragment.QSFragmentCompose"
    private const val QS_FRAGMENT_KT_CLASS = "com.android.systemui.qs.composefragment.QSFragmentComposeKt"
    private const val SHADE_SCENE_KT_CLASS = "com.android.systemui.shade.ui.composable.ShadeSceneKt"
    private const val SHADE_VIEWMODEL_CLASS = "com.android.systemui.shade.ui.viewmodel.ShadeSceneContentViewModel"
    private const val TO_SINGLE_SHADE_TRANSITION_CLASS =
        "com.android.systemui.scene.ui.composable.transitions.ToSingleShadeTransitionKt"
    private const val TRANSITION_BUILDER_CLASS = "com.android.compose.animation.scene.TransitionBuilderImpl"
    private const val ELEMENT_MATCHER_CLASS = "com.android.compose.animation.scene.ElementMatcher"
    private const val QS_ELEMENTS_CLASS = "com.android.systemui.qs.shared.ui.QuickSettings\$Elements"
    private const val PUNCH_HOLE_ELEMENT_CLASS = "com.android.systemui.notifications.ui.modifier.DrawPunchHoleElement"
    private const val BRIGHTNESS_SLIDER_KT_CLASS = "com.android.systemui.brightness.ui.compose.BrightnessSliderKt"
    private const val BRIGHTNESS_SLIDER_VM_CLASS = "com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel"
    private const val CONTAINER_COLORS_CLASS = "com.android.systemui.brightness.ui.compose.ContainerColors"
    private const val SYSUI_VIEWMODEL_KT_CLASS = "com.android.systemui.lifecycle.SysUiViewModelKt"
    private const val COMPOSABLE_LAMBDA_CLASS = "androidx.compose.runtime.internal.ComposableLambda"
    private const val MIRROR_ELEMENT_PACKAGE = "com.android.compose.ui.graphics"
    private const val NATIVE_AUTO_BRIGHTNESS_METHOD = "drawAutoBrightnessButton"
    private const val QS_BRIGHTNESS_MARGIN_DIMEN = "qs_brightness_margin_top"
    private const val MAX_SLIDER_LAMBDA_INDEX = 40
    private const val FORCE_RECOMPOSE_FLAG = 0b1
    private const val AUTO_BRIGHTNESS_TOGGLE_DP = 44f
    private const val AUTO_BRIGHTNESS_GAP_DP = 8f
    private const val GROUP_QS_AUTO_BRIGHTNESS = 0x5058544B // "PXTK"
    private const val GROUP_QQS_BRIGHTNESS = 0x5058544C
    private const val GROUP_QS_SHARED_ON = 0x5058544D
    private const val GROUP_QS_SHARED_OFF = 0x5058544E

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER,
        PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS,
    )

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isQqsBrightnessEnabled = false
    @Volatile internal var isAutoBrightnessEnabled = false
    @Volatile internal var composeBridge = ComposeRecompositionBridge(TAG)

    private val mainHandler = Handler(Looper.getMainLooper())

    // Resolved Compose & SystemUI reflection handles (all nullable, fail-soft).
    @Volatile private var function0Class: Class<*>? = null
    @Volatile private var function1Class: Class<*>? = null
    @Volatile private var function2Class: Class<*>? = null
    @Volatile private var kotlinUnit: Any? = null
    @Volatile private var modifierCompanion: Any? = null
    @Volatile private var sharedElementKey: Any? = null
    @Volatile private var sceneBrightnessElementKey: Any? = null
    @Volatile private var composableLambdaInstanceMethod: Method? = null
    @Volatile private var rememberViewModelMethod: Method? = null
    @Volatile private var brightnessContainerMethod: Method? = null
    @Volatile private var brightnessSliderMethod: Method? = null
    @Volatile private var sliderModifierIndex = -1
    @Volatile private var sliderComposerIndex = -1
    @Volatile private var androidViewMethod: Method? = null
    @Volatile private var boxScopeInstance: Any? = null
    @Volatile private var alignMethod: Method? = null
    @Volatile private var centerEndAlignment: Any? = null
    @Volatile private var sizeMethod: Method? = null
    @Volatile private var paddingMethod: Method? = null
    @Volatile private var paddingModifierMethod: Method? = null
    @Volatile private var modifierThenMethod: Method? = null
    @Volatile private var modifierFoldInMethod: Method? = null
    @Volatile private var containerColorsClass: Class<*>? = null
    @Volatile private var containerColorsCtor2: Constructor<*>? = null
    @Volatile private var containerColorsCtor3: Constructor<*>? = null

    // Live weak references captured during Compose layout passes.
    @Volatile private var qsFragmentRef: WeakReference<Any>? = null
    @Volatile private var qqsScopeRef: WeakReference<Any>? = null
    @Volatile private var qsScopeRef: WeakReference<Any>? = null
    @Volatile private var shadeSceneViewModelRef: WeakReference<Any>? = null
    @Volatile private var shadeScopeRef: WeakReference<Any>? = null
    @Volatile private var lastNativeContainerColorsRef: WeakReference<Any>? = null
    @Volatile private var punchHoleProviderRef: WeakReference<Any>? = null
    @Volatile private var shadePunchHole: Any? = null

    // Synchronized weak caches using WeakReference values to prevent value -> key strong retention cycles.
    private val qsBrightnessSlots = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val qqsTilesSlots = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val shadeQqsSlots = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val slotWrappers = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val slotOrigins = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val wrappedSlotInstances = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Any, Boolean>()))
    private val paddedSliderModifiers = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val sliderModifierOrigins = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
    private val sliderMirrorStates = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

    // Hot-path reflection and resource caches cleared on resetForTest().
    @Volatile private var cachedPunchHoleInvokeMethod: Method? = null
    private val slotInvokeMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val startGroupMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val endGroupMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val contentScopeClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    @Volatile private var cachedSplitShadeBoolId: Int = -1
    @Volatile private var cachedAutoBrightnessAvailable: Boolean? = null

    @Volatile private var androidViewFactorySlot: Any? = null
    @Volatile private var androidViewUpdateSlot: Any? = null

    /**
     * Installs QQS brightness slider and auto-brightness toggle hooks inside SystemUI.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "QsBrightnessHook already installed in ${ctx.packageName}")
            return
        }

        applySettingsSnapshot(ctx.settings)
        Logger.i(
            TAG,
            "Started",
            "Initializing QsBrightnessHook (qqsSlider=$isQqsBrightnessEnabled, autoBtn=$isAutoBrightnessEnabled)",
        )

        composeBridge.initialize(ctx.classLoader)
        resolveComposeApis(ctx.classLoader)

        ctx.settings.observe(WATCHED_KEYS) {
            handleSettingsUpdate(ctx.settings)
        }
        ctx.runtime.onContextReady {
            handleSettingsUpdate(ctx.settings)
        }

        hookQsFragmentCompose(ctx.module, ctx.classLoader)
        hookSceneContainer(ctx.module, ctx.classLoader)
        hookBrightnessSlider(ctx.module, ctx.classLoader)
    }

    /** Updates volatile feature flags directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isQqsBrightnessEnabled = settings.getBoolean(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER)
        isAutoBrightnessEnabled = settings.getBoolean(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS)
    }

    /** Processes live preference updates and schedules Compose recomposition without clearing wrap tracking. */
    internal fun handleSettingsUpdate(settings: ModuleSettings) {
        val prevQqs = isQqsBrightnessEnabled
        val prevAuto = isAutoBrightnessEnabled
        applySettingsSnapshot(settings)
        if (prevQqs == isQqsBrightnessEnabled && prevAuto == isAutoBrightnessEnabled) return

        Logger.i(
            TAG,
            "Sync",
            "Updated QsBrightness settings (qqsSlider=$isQqsBrightnessEnabled, autoBtn=$isAutoBrightnessEnabled)",
        )
        val triggerInfo = "qqs=$isQqsBrightnessEnabled,auto=$isAutoBrightnessEnabled"
        if (Looper.myLooper() == Looper.getMainLooper()) {
            composeBridge.trigger(triggerInfo)
        } else {
            mainHandler.post { composeBridge.trigger(triggerInfo) }
        }
    }

    /** Clears all slot, modifier, reflection, and weak-reference caches for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isQqsBrightnessEnabled = false
        isAutoBrightnessEnabled = false
        composeBridge = ComposeRecompositionBridge(TAG)

        function0Class = null
        function1Class = null
        function2Class = null
        kotlinUnit = null
        modifierCompanion = null
        sharedElementKey = null
        sceneBrightnessElementKey = null
        composableLambdaInstanceMethod = null
        rememberViewModelMethod = null
        brightnessContainerMethod = null
        brightnessSliderMethod = null
        sliderModifierIndex = -1
        sliderComposerIndex = -1
        androidViewMethod = null
        boxScopeInstance = null
        alignMethod = null
        centerEndAlignment = null
        sizeMethod = null
        paddingMethod = null
        paddingModifierMethod = null
        modifierThenMethod = null
        modifierFoldInMethod = null
        containerColorsClass = null
        containerColorsCtor2 = null
        containerColorsCtor3 = null

        qsFragmentRef = null
        qqsScopeRef = null
        qsScopeRef = null
        shadeSceneViewModelRef = null
        shadeScopeRef = null
        lastNativeContainerColorsRef = null
        punchHoleProviderRef = null
        shadePunchHole = null
        androidViewFactorySlot = null
        androidViewUpdateSlot = null

        clearSlotCaches()
        paddedSliderModifiers.clear()
        sliderModifierOrigins.clear()
        sliderMirrorStates.clear()
        cachedPunchHoleInvokeMethod = null
        slotInvokeMethodCache.clear()
        startGroupMethodCache.clear()
        endGroupMethodCache.clear()
        contentScopeClassCache.clear()
        cachedSplitShadeBoolId = -1
        cachedAutoBrightnessAvailable = null
    }

    internal fun clearSlotCaches() {
        qsBrightnessSlots.clear()
        qqsTilesSlots.clear()
        shadeQqsSlots.clear()
        slotWrappers.clear()
        slotOrigins.clear()
        wrappedSlotInstances.clear()
    }

    /** Restores the original unwrapped Compose slot corresponding to [slot], if wrapped. */
    internal fun unwrapSlot(slot: Any): Any = slotOrigins[slot]?.get() ?: slot

    /**
     * Returns whether the QQS brightness slider should be shown for the given layout invocation
     * based on toggle state, split-shade flag, and the `mediaInRow` Boolean argument.
     */
    internal fun shouldShowQqsBrightness(args: List<Any?>, splitShade: Boolean = false): Boolean {
        if (!isQqsBrightnessEnabled || splitShade) return false
        val mediaInRow = args.firstOrNull { it is Boolean } as? Boolean ?: return false
        return !mediaInRow
    }

    /**
     * Checks whether a `QuickQuickSettingsLayout` or `MediaAndQqsLayout` call should receive the
     * injected brightness slider based on toggle state, split-shade media flag, and wrap identity.
     */
    internal fun shouldInjectQqsLayout(args: List<Any?>, splitShade: Boolean = false): Boolean {
        if (!shouldShowQqsBrightness(args, splitShade)) return false
        val firstSlot = args.getOrNull(0) ?: return false
        return !isWrappedSlot(firstSlot)
    }

    internal fun isWrappedSlot(slot: Any?): Boolean =
        slot != null && wrappedSlotInstances.contains(slot)

    /**
     * Wraps a `Function2` tiles slot so [composeBrightness] runs directly above [tiles].
     * Exposed internally for deterministic unit testing of ordering and double-wrap prevention.
     */
    internal fun getOrCreatePrependedSlot(
        cache: MutableMap<Any, WeakReference<Any>>,
        original: Any,
        tag: String,
        composeBrightness: (Any) -> Unit,
    ): Any? {
        cache[original]?.get()?.let { return it }
        val fn2 = function2Class ?: return null
        val proxy = createFunction2Proxy(fn2, tag) { composer, changed ->
            composeBridge.observe(listOf(composer))
            startGroup(composer, GROUP_QQS_BRIGHTNESS)
            try {
                if (isQqsBrightnessEnabled) {
                    composeBrightness(composer)
                }
            } finally {
                endGroup(composer)
            }
            invokeComposableSlot(original, composer, changed)
        }
        cache[original] = WeakReference(proxy)
        slotOrigins[proxy] = WeakReference(original)
        wrappedSlotInstances.add(proxy)
        return proxy
    }

    /**
     * Returns whether a `BrightnessSlider` call carries Compose's forced-restart bit (`changed and 1`),
     * which must skip sibling `AndroidView` emission to keep the slot table balanced.
     */
    internal fun isSliderRestart(args: List<Any?>, composerIndex: Int): Boolean {
        if (composerIndex < 0) return false
        val changed = args.getOrNull(composerIndex + 1) as? Int ?: return false
        return (changed and FORCE_RECOMPOSE_FLAG) != 0
    }

    /**
     * Resolves the slider `Modifier` by prepending end padding when [shouldPad] is true, or
     * restoring the unwrapped original `Modifier` when disabled so toggles apply live.
     */
    internal fun resolveSliderModifier(incoming: Any, shouldPad: Boolean): Any {
        val original = sliderModifierOrigins[incoming]?.get() ?: incoming
        if (!shouldPad) return original
        paddedSliderModifiers[original]?.get()?.let { return it }
        val padded = buildPaddedSliderModifier(original) ?: return original
        paddedSliderModifiers[original] = WeakReference(padded)
        sliderModifierOrigins[padded] = WeakReference(original)
        return padded
    }

    /**
     * Detects whether a brightness slider `Modifier` chain belongs to the mirrored overlay
     * painted above the shade during drags, where the auto-brightness button should stay hidden.
     */
    internal fun isSliderMirroringModifier(modifier: Any): Boolean {
        sliderMirrorStates[modifier]?.let { return it }
        val mirroring = collectModifierElementNames(modifier).any(::isMirrorElementClassName)
        sliderMirrorStates[modifier] = mirroring
        return mirroring
    }

    internal fun isMirrorElementClassName(name: String): Boolean {
        val simple = name.substringAfterLast('.')
        return name.startsWith(MIRROR_ELEMENT_PACKAGE) && (
            simple.startsWith("DrawInContainer") ||
                simple.startsWith("DrawInOverlay") ||
                simple == "ContainerElement"
            )
    }

    internal fun setComposeHandlesForTest(
        fn2: Class<*>? = null,
        unit: Any? = null,
        modifierCompanion: Any? = null,
        padding: Method? = null,
        then: Method? = null,
        foldIn: Method? = null,
        qsScope: Any? = null,
        sharedKey: Any? = null,
    ) {
        if (fn2 != null) this.function2Class = fn2
        if (unit != null) this.kotlinUnit = unit
        if (modifierCompanion != null) this.modifierCompanion = modifierCompanion
        if (padding != null) this.paddingMethod = padding
        if (then != null) this.modifierThenMethod = then
        if (foldIn != null) this.modifierFoldInMethod = foldIn
        if (qsScope != null) this.qsScopeRef = WeakReference(qsScope)
        if (sharedKey != null) this.sharedElementKey = sharedKey
    }

    private fun hookQsFragmentCompose(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_QS_FRAGMENT)
        val qsFragmentClass = loadOptionalClass(classLoader, QS_FRAGMENT_CLASS)
        val qsLayoutClass = loadOptionalClass(classLoader, QS_FRAGMENT_KT_CLASS)
        if (qsFragmentClass == null || qsLayoutClass == null) {
            Logger.d(TAG, "Probe", "QSFragmentCompose classes absent; skipping fragment QQS hook")
            return
        }

        qsFragmentClass.declaredMethods.filter {
            it.name == "QuickQuickSettingsElement" || it.name == "QuickSettingsElement"
        }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookBeforeGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                chain.thisObject?.let { qsFragmentRef = WeakReference(it) }
                val scope = chain.args.getOrNull(0)
                if (scope != null && isContentScope(scope)) {
                    if (method.name == "QuickQuickSettingsElement") {
                        qqsScopeRef = WeakReference(scope)
                    } else {
                        qsScopeRef = WeakReference(scope)
                    }
                }
            }
        }

        qsLayoutClass.declaredMethods.filter { it.name.startsWith("QuickSettingsLayout") }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookModifyArgsGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                if (chain.args.size < 2) return@hookModifyArgsGuarded null
                val brightness = chain.args[0] ?: return@hookModifyArgsGuarded null
                if (!isQqsBrightnessEnabled) {
                    val unwrapped = unwrapSlot(brightness)
                    return@hookModifyArgsGuarded if (unwrapped !== brightness) {
                        chain.args.toTypedArray().apply { this[0] = unwrapped }
                    } else {
                        null
                    }
                }
                if (isWrappedSlot(brightness)) return@hookModifyArgsGuarded null
                val sharedSlot = getOrCreateSharedQsBrightnessSlot(brightness) ?: return@hookModifyArgsGuarded null
                val fitted = fitSlot(method.parameterTypes[0], sharedSlot) ?: return@hookModifyArgsGuarded null
                chain.args.toTypedArray().apply { this[0] = fitted }
            }
        }

        qsLayoutClass.declaredMethods.filter { it.name.startsWith("QuickQuickSettingsLayout") }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookModifyArgsGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                val tiles = chain.args.getOrNull(0) ?: return@hookModifyArgsGuarded null
                if (!shouldShowQqsBrightness(chain.args, splitShade = false)) {
                    val unwrapped = unwrapSlot(tiles)
                    return@hookModifyArgsGuarded if (unwrapped !== tiles) {
                        chain.args.toTypedArray().apply { this[0] = unwrapped }
                    } else {
                        null
                    }
                }
                if (isWrappedSlot(tiles)) return@hookModifyArgsGuarded null
                val wrapped = getOrCreatePrependedSlot(qqsTilesSlots, tiles, "PXTKQqsTiles") { composer ->
                    composeQqsBrightness(composer)
                } ?: return@hookModifyArgsGuarded null
                val fitted = fitSlot(method.parameterTypes[0], wrapped) ?: return@hookModifyArgsGuarded null
                chain.args.toTypedArray().apply { this[0] = fitted }
            }
        }

        Logger.i(TAG, "Init", "Installed QsBrightness fragment hooks")
    }

    private fun hookSceneContainer(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_SCENE_CONTAINER)
        val shadeSceneClass = loadOptionalClass(classLoader, SHADE_SCENE_KT_CLASS)
        if (shadeSceneClass == null) {
            Logger.d(TAG, "Probe", "ShadeSceneKt absent; skipping SceneContainer QQS hook")
            return
        }

        shadeSceneClass.declaredMethods.filter { it.name == "SingleShade" }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookBeforeGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                chain.args.forEach { arg ->
                    if (arg == null) return@forEach
                    if (arg.javaClass.name == SHADE_VIEWMODEL_CLASS) {
                        shadeSceneViewModelRef = WeakReference(arg)
                    }
                    if (isContentScope(arg)) {
                        shadeScopeRef = WeakReference(arg)
                    }
                }
            }
        }

        shadeSceneClass.declaredMethods.filter { it.name.startsWith("MediaAndQqsLayout") }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookModifyArgsGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                val qqs = chain.args.getOrNull(0) ?: return@hookModifyArgsGuarded null
                if (!shouldShowQqsBrightness(chain.args, splitShade = isSplitShade())) {
                    val unwrapped = unwrapSlot(qqs)
                    return@hookModifyArgsGuarded if (unwrapped !== qqs) {
                        chain.args.toTypedArray().apply { this[0] = unwrapped }
                    } else {
                        null
                    }
                }
                if (isWrappedSlot(qqs)) return@hookModifyArgsGuarded null
                val wrapped = getOrCreatePrependedSlot(shadeQqsSlots, qqs, "PXTKShadeQqs") { composer ->
                    composeShadeBrightness(composer)
                } ?: return@hookModifyArgsGuarded null
                val fitted = fitSlot(method.parameterTypes[0], wrapped) ?: return@hookModifyArgsGuarded null
                chain.args.toTypedArray().apply { this[0] = fitted }
            }
        }

        hookShadeTransitionBrightnessFade(module, classLoader, health)
        hookNotificationPunchHole(module, classLoader, health)
        Logger.i(TAG, "Init", "Installed QsBrightness SceneContainer hooks")
    }

    private fun hookShadeTransitionBrightnessFade(
        module: XposedModule,
        classLoader: ClassLoader,
        health: io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle,
    ) {
        val builderClass = loadOptionalClass(classLoader, TRANSITION_BUILDER_CLASS) ?: return
        val transitionClass = loadOptionalClass(classLoader, TO_SINGLE_SHADE_TRANSITION_CLASS) ?: return
        val fadeMethod = builderClass.declaredMethods.firstOrNull { method ->
            method.name.startsWith("fade") &&
                Modifier.isStatic(method.modifiers) &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == builderClass &&
                method.parameterTypes[1].name == ELEMENT_MATCHER_CLASS
        }?.apply { isAccessible = true } ?: run {
            Logger.d(TAG, "Probe", "TransitionBuilderImpl.fade helper absent")
            return
        }

        transitionClass.declaredMethods.filter { it.name == "toSingleShadeTransition" }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookAfterGuarded(method, health) { chain, _ ->
                if (!isQqsBrightnessEnabled) return@hookAfterGuarded
                val builder = chain.args.firstOrNull() ?: return@hookAfterGuarded
                val key = sceneBrightnessElementKey ?: sharedElementKey ?: return@hookAfterGuarded
                fadeMethod.invoke(null, builder, key)
            }
        }
    }

    private fun hookNotificationPunchHole(
        module: XposedModule,
        classLoader: ClassLoader,
        health: io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle,
    ) {
        val elementClass = loadOptionalClass(classLoader, PUNCH_HOLE_ELEMENT_CLASS) ?: return
        elementClass.declaredMethods.filter { it.name == "create" }.forEach { method ->
            module.hookBeforeGuarded(method, health) { chain ->
                val instance = chain.thisObject ?: return@hookBeforeGuarded
                if (instance === shadePunchHole) return@hookBeforeGuarded
                val provider = runCatching {
                    findField(instance.javaClass, "roundRectProvider")?.get(instance)
                }.onFailure { e ->
                    Logger.d(TAG, "Probe", "DrawPunchHoleElement.roundRectProvider absent: ${e.message}")
                }.getOrNull() ?: return@hookBeforeGuarded
                punchHoleProviderRef = WeakReference(provider)
            }
        }

        val fn0 = function0Class ?: return
        val proxyProvider = createFunction0Proxy(fn0, "PXTKPunchHoleProvider") {
            val provider = punchHoleProviderRef?.get() ?: return@createFunction0Proxy null
            runCatching {
                val invoke = cachedPunchHoleInvokeMethod?.takeIf { it.declaringClass.isInstance(provider) }
                    ?: provider.javaClass.methods.firstOrNull { it.name == "invoke" && it.parameterCount == 0 }
                        ?.also { cachedPunchHoleInvokeMethod = it }
                invoke?.invoke(provider)
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Punch-hole roundRectProvider invoke skipped: ${e.message}")
            }.getOrNull()
        }

        shadePunchHole = runCatching {
            val ctor = elementClass.declaredConstructors.firstOrNull {
                it.parameterCount == 1 && it.parameterTypes[0].isAssignableFrom(fn0)
            }?.apply { isAccessible = true }
            if (ctor != null) {
                ctor.newInstance(proxyProvider)
            } else {
                allocateInstanceUnsafe(elementClass)?.also { allocated ->
                    findField(allocated.javaClass, "roundRectProvider")?.set(allocated, proxyProvider)
                }
            }
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to build shade DrawPunchHoleElement: ${e.message}")
        }.getOrNull()
    }

    private fun hookBrightnessSlider(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(CIRCUIT_AUTO_BRIGHTNESS)
        val sliderKtClass = loadOptionalClass(classLoader, BRIGHTNESS_SLIDER_KT_CLASS)
        if (sliderKtClass == null) {
            Logger.d(TAG, "Probe", "BrightnessSliderKt absent; skipping auto-brightness button hook")
            return
        }

        if (sliderKtClass.declaredMethods.any { it.name == NATIVE_AUTO_BRIGHTNESS_METHOD }) {
            Logger.i(TAG, "Skipped", "ROM already ships $NATIVE_AUTO_BRIGHTNESS_METHOD; skipping button injection")
            return
        }

        // Observe Compose trigger state in BrightnessSliderContainer and its synthetic lambdas so
        // toggling the auto-brightness button preference live forces a clean non-restart recomposition.
        sliderKtClass.declaredMethods.filter { it.name == "BrightnessSliderContainer" }.forEach { method ->
            module.safeDeoptimize(method, TAG)
            module.hookBeforeGuarded(method, health) { chain ->
                composeBridge.observe(chain.args)
                captureContainerColors(chain.args)
            }
        }

        val viewModelClass = loadOptionalClass(classLoader, BRIGHTNESS_SLIDER_VM_CLASS)
        val fn2 = function2Class
        if (viewModelClass != null && fn2 != null) {
            for (idx in 0..MAX_SLIDER_LAMBDA_INDEX) {
                val lambdaClass = loadOptionalClass(classLoader, "$BRIGHTNESS_SLIDER_KT_CLASS\$\$ExternalSyntheticLambda$idx")
                    ?: continue
                val capturesVm = fn2.isAssignableFrom(lambdaClass) &&
                    lambdaClass.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == viewModelClass }
                if (!capturesVm) continue
                lambdaClass.declaredMethods.filter { it.name == "invoke" && it.parameterCount == 2 }.forEach { invoke ->
                    module.hookBeforeGuarded(invoke, health) { chain ->
                        composeBridge.observe(chain.args)
                    }
                }
            }
        }

        val sliderMethod = brightnessSliderMethod ?: run {
            Logger.d(TAG, "Probe", "BrightnessSlider method signature not resolved; skipping button hook")
            return
        }
        val modIndex = sliderModifierIndex
        val compIndex = sliderComposerIndex
        if (modIndex < 0 || compIndex < 0) {
            Logger.d(TAG, "Probe", "BrightnessSlider modifier/composer indexes unresolved")
            return
        }

        // Keep chain.proceed strictly outside every module try/catch block per FeatureHealthGuard invariant.
        module.hook(sliderMethod).intercept { chain ->
            var modifiedArgs: Array<Any?>? = null
            var isRestart = false
            var shouldShowButton = false
            var composer: Any? = null

            if (!health.isTripped) {
                try {
                    isRestart = isSliderRestart(chain.args, compIndex)
                    if (!isRestart) {
                        composeBridge.observe(chain.args)
                        composer = chain.args.getOrNull(compIndex)
                        val incoming = chain.args.getOrNull(modIndex)
                        val mirroring = incoming != null && isSliderMirroringModifier(incoming)
                        shouldShowButton = isAutoBrightnessEnabled && !mirroring && isAutoBrightnessAvailable()
                        if (incoming != null) {
                            val resolved = resolveSliderModifier(incoming, shouldPad = shouldShowButton)
                            if (resolved !== incoming) {
                                modifiedArgs = chain.args.toTypedArray().apply { this[modIndex] = resolved }
                            }
                        }
                    }
                    health.recordSuccess()
                } catch (e: VirtualMachineError) {
                    throw e
                } catch (t: Throwable) {
                    health.recordFailure(t, "BrightnessSlider#pre")
                }
            }

            val result = if (modifiedArgs != null) {
                chain.proceed(modifiedArgs)
            } else {
                chain.proceed()
            }

            if (!health.isTripped && !isRestart && composer != null) {
                try {
                    startGroup(composer, GROUP_QS_AUTO_BRIGHTNESS)
                    try {
                        if (shouldShowButton) {
                            composeAutoBrightnessToggle(composer)
                        }
                    } finally {
                        endGroup(composer)
                    }
                    health.recordSuccess()
                } catch (e: VirtualMachineError) {
                    throw e
                } catch (t: Throwable) {
                    health.recordFailure(t, "BrightnessSlider#post")
                }
            }

            result
        }

        Logger.i(TAG, "Init", "Installed auto-brightness slider button hook")
    }

    private fun composeQqsBrightness(composer: Any) {
        val scope = qqsScopeRef?.get()
        val key = sharedElementKey
        if (scope != null && key != null) {
            composeElement(scope, key, composer) { innerComposer ->
                composeQsFragmentBrightness(innerComposer)
            }
        } else {
            composeQsFragmentBrightness(composer)
        }
    }

    private fun composeQsFragmentBrightness(composer: Any) {
        val fragment = qsFragmentRef?.get() ?: return
        val vm = runCatching {
            val rootVm = findField(fragment.javaClass, "viewModel")?.get(fragment) ?: return@runCatching null
            val containerVm = findField(rootVm.javaClass, "containerViewModel")?.get(rootVm) ?: return@runCatching null
            findField(containerVm.javaClass, "brightnessSliderViewModel")?.get(containerVm)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading QSFragmentCompose brightnessSliderViewModel: ${e.message}")
        }.getOrNull() ?: return
        composeBrightnessContainer(composer, vm, modifierCompanion)
    }

    private fun composeShadeBrightness(composer: Any) {
        val containerVm = rememberShadeContainerViewModel(composer) ?: return
        val brightnessVm = runCatching {
            findField(containerVm.javaClass, "brightnessSliderViewModel")?.get(containerVm)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading Shade container brightnessSliderViewModel: ${e.message}")
        }.getOrNull() ?: return

        val scope = shadeScopeRef?.get()
        val key = sceneBrightnessElementKey ?: sharedElementKey
        val baseModifier = sceneSliderModifier()
        val punchHole = shadePunchHole
        val modifier = if (baseModifier != null && punchHole != null) {
            runCatching {
                modifierThenMethod?.invoke(baseModifier, punchHole) ?: baseModifier
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Failed chaining shadePunchHole modifier: ${e.message}")
            }.getOrDefault(baseModifier)
        } else {
            baseModifier
        }

        if (scope != null && key != null) {
            composeElement(scope, key, composer) { innerComposer ->
                composeBrightnessContainer(innerComposer, brightnessVm, modifier)
            }
        } else {
            composeBrightnessContainer(composer, brightnessVm, modifier)
        }
    }

    private fun rememberShadeContainerViewModel(composer: Any): Any? {
        val rememberMethod = rememberViewModelMethod ?: return null
        val shadeVm = shadeSceneViewModelRef?.get() ?: return null
        val factory = runCatching {
            findField(shadeVm.javaClass, "qsContainerViewModelFactory")?.get(shadeVm)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "ShadeSceneContentViewModel.qsContainerViewModelFactory absent: ${e.message}")
        }.getOrNull() ?: return null
        val fn0 = function0Class ?: return null

        val createMethod = factory.javaClass.methods.firstOrNull {
            it.name == "create" && it.parameterCount == 1 && it.parameterTypes[0] == java.lang.Boolean.TYPE
        } ?: return null
        val provider = createFunction0Proxy(fn0, "PXTKQsVmFactory") {
            runCatching { createMethod.invoke(factory, false) }.onFailure { e ->
                Logger.e(TAG, "Error", "qsContainerViewModelFactory.create(false) failed", e)
            }.getOrNull()
        }

        val parameterTypes = rememberMethod.parameterTypes
        val composerIndex = parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
        if (composerIndex < 0) return null

        var defaultMask = 0
        var keyFilled = false
        val args = arrayOfNulls<Any>(parameterTypes.size)
        for (i in parameterTypes.indices) {
            val type = parameterTypes[i]
            when {
                i == composerIndex -> args[i] = composer
                i > composerIndex -> args[i] = 0
                type == String::class.java && !keyFilled -> {
                    keyFilled = true
                    args[i] = "pxtk_qqs_brightness"
                }
                type.name == "kotlin.jvm.functions.Function0" -> args[i] = provider
                else -> {
                    defaultMask = defaultMask or (1 shl i)
                    args[i] = null
                }
            }
        }
        if (parameterTypes.size - composerIndex - 1 == 2) {
            args[parameterTypes.size - 1] = defaultMask
        }

        return runCatching { rememberMethod.invoke(null, *args) }.onFailure { e ->
            Logger.e(TAG, "Error", "SysUiViewModelKt.rememberViewModel invocation failed", e)
        }.getOrNull()
    }

    private fun composeBrightnessContainer(composer: Any, viewModel: Any, modifier: Any?) {
        val container = brightnessContainerMethod ?: return
        val colors = resolveContainerColors(ProcessRuntime.currentContext) ?: return
        val parameterTypes = container.parameterTypes
        val composerIndex = parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
        if (composerIndex < 0) return

        var defaultMask = 0
        val args = arrayOfNulls<Any>(parameterTypes.size)
        for (i in parameterTypes.indices) {
            val type = parameterTypes[i]
            when {
                i == composerIndex -> args[i] = composer
                i > composerIndex -> args[i] = 0
                type.name == BRIGHTNESS_SLIDER_VM_CLASS -> args[i] = viewModel
                type.name == "androidx.compose.ui.Modifier" -> args[i] = modifier ?: modifierCompanion
                type.name == CONTAINER_COLORS_CLASS -> args[i] = colors
                type == java.lang.Boolean.TYPE -> {
                    defaultMask = defaultMask or (1 shl i)
                    args[i] = false
                }
                else -> {
                    defaultMask = defaultMask or (1 shl i)
                    args[i] = null
                }
            }
        }
        if (parameterTypes.size - composerIndex - 1 == 2) {
            args[parameterTypes.size - 1] = defaultMask
        }

        runCatching { container.invoke(null, *args) }.onFailure { e ->
            Logger.e(TAG, "Error", "BrightnessSliderContainer invocation failed", e)
        }
    }

    private fun composeAutoBrightnessToggle(composer: Any) {
        val androidView = androidViewMethod ?: return
        val scope = boxScopeInstance ?: return
        val align = alignMethod ?: return
        val centerEnd = centerEndAlignment ?: return
        val size = sizeMethod ?: return
        val empty = modifierCompanion ?: return
        val factory = getOrCreateAndroidViewFactory() ?: return
        val update = getOrCreateAndroidViewUpdate() ?: return

        val sized = size.invoke(null, empty, AUTO_BRIGHTNESS_TOGGLE_DP)
        val aligned = align.invoke(scope, sized, centerEnd)
        androidView.invoke(null, factory, aligned, update, composer, 0, 0)
    }

    private fun getOrCreateAndroidViewFactory(): Any? {
        androidViewFactorySlot?.let { return it }
        val fn1 = function1Class ?: return null
        val factory = createFunction1Proxy(fn1, "PXTKAutoBrightFactory") { arg ->
            (arg as? Context)?.let { AutoBrightnessToggleView(it) }
        }
        androidViewFactorySlot = factory
        return factory
    }

    private fun getOrCreateAndroidViewUpdate(): Any? {
        androidViewUpdateSlot?.let { return it }
        val fn1 = function1Class ?: return null
        val update = createFunction1Proxy(fn1, "PXTKAutoBrightUpdate") { _ ->
            // AutoBrightnessToggleView syncs on attach and via its SCREEN_BRIGHTNESS_MODE observer;
            // running Settings.System.getInt on every slider drag frame stalls the UI thread.
            kotlinUnit
        }
        androidViewUpdateSlot = update
        return update
    }

    internal fun getOrCreateSharedQsBrightnessSlot(brightness: Any): Any? {
        if (isWrappedSlot(brightness)) return brightness
        qsBrightnessSlots[brightness]?.get()?.let { return it }
        if (qsScopeRef?.get() == null) return null
        val key = sharedElementKey ?: return null
        val fn2 = function2Class ?: return null

        val slot = createFunction2Proxy(fn2, "PXTKSharedBrightness") { composer, changed ->
            composeBridge.observe(listOf(composer))
            val liveScope = qsScopeRef?.get()
            if (isQqsBrightnessEnabled && liveScope != null) {
                startGroup(composer, GROUP_QS_SHARED_ON)
                try {
                    composeElement(liveScope, key, composer) { innerComposer ->
                        invokeComposableSlot(brightness, innerComposer, changed)
                    }
                } finally {
                    endGroup(composer)
                }
            } else {
                startGroup(composer, GROUP_QS_SHARED_OFF)
                try {
                    invokeComposableSlot(brightness, composer, changed)
                } finally {
                    endGroup(composer)
                }
            }
        }
        qsBrightnessSlots[brightness] = WeakReference(slot)
        slotOrigins[slot] = WeakReference(brightness)
        wrappedSlotInstances.add(slot)
        return slot
    }

    private fun composeElement(scope: Any, key: Any, composer: Any, content: (Any) -> Unit) {
        val elementMethod = scope.javaClass.methods.firstOrNull {
            it.name == "Element" && it.parameterTypes.size == 5
        }
        val fn3 = function2Class?.classLoader?.let { loadOptionalClass(it, "kotlin.jvm.functions.Function3") }
        if (elementMethod == null || fn3 == null) {
            content(composer)
            return
        }
        val elementContent = Proxy.newProxyInstance(fn3.classLoader, arrayOf(fn3)) { proxy, method, proxyArgs ->
            when (method.name) {
                "invoke" -> {
                    val innerComposer = proxyArgs?.getOrNull(1) ?: composer
                    content(innerComposer)
                    kotlinUnit
                }
                "equals" -> proxy === proxyArgs?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "PXTKBrightnessElement"
                else -> null
            }
        }
        runCatching {
            elementMethod.invoke(scope, key, modifierCompanion, elementContent, composer, 0)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "ContentScope.Element invoke fell back inline: ${e.message}")
            content(composer)
        }
    }

    private fun resolveContainerColors(context: Context?): Any? {
        var mirrorColor = 0
        if (context != null) {
            val id = context.resources.getIdentifier("shade_panel_fallback", "color", IpcContract.SYSTEMUI_PACKAGE)
            if (id != 0) {
                mirrorColor = runCatching { context.getColor(id) }.onFailure { e ->
                    Logger.d(TAG, "Probe", "Failed reading shade_panel_fallback color: ${e.message}")
                }.getOrDefault(0)
            }
        }
        val zeroColor = packComposeColor(0)
        val packedMirror = packComposeColor(mirrorColor)
        containerColorsCtor2?.let { ctor ->
            runCatching { return ctor.newInstance(zeroColor, packedMirror) }.onFailure { e ->
                Logger.d(TAG, "Probe", "ContainerColors(Long, Long) ctor failed: ${e.message}")
            }
        }
        containerColorsCtor3?.let { ctor ->
            runCatching { return ctor.newInstance(zeroColor, packedMirror, null) }.onFailure { e ->
                Logger.d(TAG, "Probe", "ContainerColors(Long, Long, Marker) ctor failed: ${e.message}")
            }
        }
        return lastNativeContainerColorsRef?.get()
    }

    private fun captureContainerColors(args: List<Any?>) {
        val colorsClass = containerColorsClass ?: return
        val match = args.firstOrNull { it != null && colorsClass.isInstance(it) } ?: return
        lastNativeContainerColorsRef = WeakReference(match)
    }

    private fun buildPaddedSliderModifier(original: Any): Any? {
        val padding = paddingMethod ?: return null
        val then = modifierThenMethod ?: return null
        val empty = modifierCompanion ?: return null
        return runCatching {
            val endDp = AUTO_BRIGHTNESS_TOGGLE_DP + AUTO_BRIGHTNESS_GAP_DP
            val padded = padding.invoke(null, empty, 0f, 0f, endDp, 0f)
            then.invoke(padded, original)
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed building padded slider Modifier", e)
        }.getOrNull()
    }

    private fun sceneSliderModifier(): Any? {
        val empty = modifierCompanion ?: return null
        val context = ProcessRuntime.currentContext ?: return empty
        val id = context.resources.getIdentifier(QS_BRIGHTNESS_MARGIN_DIMEN, "dimen", IpcContract.SYSTEMUI_PACKAGE)
        if (id == 0) return empty
        val density = context.resources.displayMetrics.density
        if (density <= 0f) return empty
        val verticalDp = context.resources.getDimension(id) / density
        return runCatching {
            paddingModifierMethod?.invoke(null, empty, 0f, verticalDp)
                ?: paddingMethod?.invoke(null, empty, 0f, verticalDp, 0f, verticalDp)
                ?: empty
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed applying $QS_BRIGHTNESS_MARGIN_DIMEN padding: ${e.message}")
        }.getOrDefault(empty)
    }

    private fun collectModifierElementNames(modifier: Any): List<String> {
        val foldIn = modifierFoldInMethod ?: return emptyList()
        val fn2 = function2Class ?: return emptyList()
        val names = ArrayList<String>()
        val op = createLambdaProxy(fn2, "PXTKModifierFold") { proxyArgs ->
            proxyArgs?.getOrNull(1)?.let { element -> names.add(element.javaClass.name) }
            names
        }
        return runCatching {
            foldIn.invoke(modifier, names, op)
            names
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Modifier.foldIn inspection failed: ${e.message}")
        }.getOrDefault(emptyList())
    }

    private fun fitSlot(parameterType: Class<*>, slot: Any): Any? {
        if (parameterType.isInstance(slot)) return slot
        if (parameterType.name != COMPOSABLE_LAMBDA_CLASS) return null
        slotWrappers[slot]?.get()?.let { return it }
        val factory = composableLambdaInstanceMethod ?: return null
        val wrapper = runCatching {
            factory.invoke(null, System.identityHashCode(slot), true, slot)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "ComposableLambdaKt.composableLambdaInstance failed: ${e.message}")
        }.getOrNull() ?: return null
        slotWrappers[slot] = WeakReference(wrapper)
        slotOrigins[wrapper] = WeakReference(unwrapSlot(slot))
        wrappedSlotInstances.add(wrapper)
        return wrapper
    }

    private fun invokeComposableSlot(slot: Any, composer: Any, changed: Any?) {
        val clazz = slot.javaClass
        val invoke = slotInvokeMethodCache[clazz]
            ?: clazz.methods.firstOrNull { it.name == "invoke" && it.parameterCount == 2 }
                ?.also { slotInvokeMethodCache[clazz] = it }
            ?: return
        invoke.invoke(slot, composer, changed ?: 0)
    }

    private fun startGroup(composer: Any, key: Int) {
        val clazz = composer.javaClass
        val method = startGroupMethodCache[clazz]
            ?: clazz.methods.firstOrNull {
                (it.name == "startReplaceGroup" || it.name == "startReplaceableGroup") &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == java.lang.Integer.TYPE
            }?.also { startGroupMethodCache[clazz] = it }
            ?: return
        method.invoke(composer, key)
    }

    private fun endGroup(composer: Any) {
        val clazz = composer.javaClass
        val method = endGroupMethodCache[clazz]
            ?: clazz.methods.firstOrNull {
                (it.name == "endReplaceGroup" || it.name == "endReplaceableGroup") && it.parameterCount == 0
            }?.also { endGroupMethodCache[clazz] = it }
            ?: return
        method.invoke(composer)
    }

    private fun isContentScope(arg: Any): Boolean {
        val clazz = arg.javaClass
        return contentScopeClassCache.computeIfAbsent(clazz) { c ->
            c.interfaces.any { it.name == "com.android.compose.animation.scene.ContentScope" } ||
                c.methods.any { it.name == "Element" && it.parameterTypes.size == 5 }
        }
    }

    private fun isSplitShade(): Boolean {
        val context = ProcessRuntime.currentContext ?: return false
        var id = cachedSplitShadeBoolId
        if (id < 0) {
            id = context.resources.getIdentifier(
                "config_use_split_notification_shade",
                "bool",
                IpcContract.SYSTEMUI_PACKAGE,
            )
            cachedSplitShadeBoolId = id
        }
        return id != 0 && runCatching { context.resources.getBoolean(id) }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading config_use_split_notification_shade: ${e.message}")
        }.getOrDefault(false)
    }

    private fun isAutoBrightnessAvailable(): Boolean {
        cachedAutoBrightnessAvailable?.let { return it }
        val resources = Resources.getSystem()
        val id = resources.getIdentifier("config_automatic_brightness_available", "bool", "android")
        val available = id == 0 || runCatching { resources.getBoolean(id) }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading config_automatic_brightness_available: ${e.message}")
        }.getOrDefault(true)
        cachedAutoBrightnessAvailable = available
        return available
    }

    private fun packComposeColor(argb: Int): Long = (argb.toLong() and 0xFFFFFFFFL) shl 32

    private fun createLambdaProxy(iface: Class<*>, label: String, onInvoke: (Array<Any?>?) -> Any?): Any =
        Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { proxy, method, args ->
            when (method.name) {
                "invoke" -> onInvoke(args)
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> label
                else -> null
            }
        }

    private fun createFunction0Proxy(fn0: Class<*>, label: String, block: () -> Any?): Any =
        createLambdaProxy(fn0, label) { block() }

    private fun createFunction1Proxy(fn1: Class<*>, label: String, block: (Any?) -> Any?): Any =
        createLambdaProxy(fn1, label) { args -> block(args?.getOrNull(0)) }

    private fun createFunction2Proxy(fn2: Class<*>, label: String, block: (Any, Any?) -> Unit): Any =
        createLambdaProxy(fn2, label) { args ->
            val composer = args?.getOrNull(0)
            if (composer != null) block(composer, args.getOrNull(1))
            kotlinUnit
        }

    private fun allocateInstanceUnsafe(clazz: Class<*>): Any? {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz)
    }

    private fun loadOptionalClass(classLoader: ClassLoader, name: String): Class<*>? = runCatching {
        classLoader.loadClass(name)
    }.onFailure { e ->
        Logger.d(TAG, "Probe", "Optional class absent ($name): ${e.message}")
    }.getOrNull()

    private fun resolveStaticObjectField(clazz: Class<*>?, name: String): Any? {
        if (clazz == null) return null
        return runCatching {
            val field = clazz.getDeclaredField(name).apply { isAccessible = true }
            if (Modifier.isStatic(field.modifiers)) {
                field.get(null)
            } else {
                val instance = clazz.getDeclaredField("\$\$INSTANCE").apply { isAccessible = true }.get(null)
                field.get(instance)
            }
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Field $name missing on ${clazz.simpleName}: ${e.message}")
        }.getOrNull()
    }

    private fun resolveComposeApis(cl: ClassLoader) {
        function0Class = loadOptionalClass(cl, "kotlin.jvm.functions.Function0")
        function1Class = loadOptionalClass(cl, "kotlin.jvm.functions.Function1")
        function2Class = loadOptionalClass(cl, "kotlin.jvm.functions.Function2")

        kotlinUnit = resolveStaticObjectField(loadOptionalClass(cl, "kotlin.Unit"), "INSTANCE")
        val modifierClass = loadOptionalClass(cl, "androidx.compose.ui.Modifier")
        modifierCompanion = resolveStaticObjectField(modifierClass, "Companion")
        modifierThenMethod = modifierClass?.declaredMethods?.firstOrNull {
            it.name == "then" && it.parameterTypes.size == 1
        }
        modifierFoldInMethod = modifierClass?.declaredMethods?.firstOrNull {
            it.name == "foldIn" && it.parameterTypes.size == 2
        }

        rememberViewModelMethod = loadOptionalClass(cl, SYSUI_VIEWMODEL_KT_CLASS)
            ?.declaredMethods?.firstOrNull { it.name == "rememberViewModel" }

        composableLambdaInstanceMethod = loadOptionalClass(cl, "androidx.compose.runtime.internal.ComposableLambdaKt")
            ?.declaredMethods?.firstOrNull {
                it.name == "composableLambdaInstance" &&
                    it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == java.lang.Integer.TYPE &&
                    it.parameterTypes[1] == java.lang.Boolean.TYPE
            }?.apply { isAccessible = true }

        sceneBrightnessElementKey = resolveStaticObjectField(loadOptionalClass(cl, QS_ELEMENTS_CLASS), "BrightnessSlider")
        sharedElementKey = runCatching {
            val keyClass = loadOptionalClass(cl, "com.android.compose.animation.scene.ElementKey") ?: return@runCatching null
            val ctor = keyClass.declaredConstructors.firstOrNull { it.parameterTypes.size == 6 }
                ?.apply { isAccessible = true } ?: return@runCatching null
            ctor.newInstance("PXTKBrightnessSlider", null, null, false, 14, null)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to construct ElementKey: ${e.message}")
        }.getOrNull()

        val sliderKtClass = loadOptionalClass(cl, BRIGHTNESS_SLIDER_KT_CLASS)
        brightnessContainerMethod = sliderKtClass?.declaredMethods
            ?.firstOrNull { it.name == "BrightnessSliderContainer" }
            ?.apply { isAccessible = true }

        brightnessSliderMethod = sliderKtClass?.declaredMethods?.firstOrNull { method ->
            method.name == "BrightnessSlider" &&
                method.parameterTypes.any { it.name == "kotlin.ranges.IntRange" } &&
                method.parameterTypes.count { it.name == "androidx.compose.ui.Modifier" } == 1 &&
                method.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }.let { idx ->
                    idx >= 0 && method.parameterTypes.getOrNull(idx + 1) == java.lang.Integer.TYPE
                }
        }?.apply { isAccessible = true } ?: sliderKtClass?.declaredMethods?.firstOrNull { method ->
            method.name == "BrightnessSlider" &&
                method.parameterTypes.any { it.name == "androidx.compose.ui.Modifier" } &&
                method.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }.let { idx ->
                    idx >= 0 && method.parameterTypes.getOrNull(idx + 1) == java.lang.Integer.TYPE
                }
        }?.apply { isAccessible = true }

        brightnessSliderMethod?.let { slider ->
            sliderModifierIndex = slider.parameterTypes.indexOfFirst { it.name == "androidx.compose.ui.Modifier" }
            sliderComposerIndex = slider.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
        }

        androidViewMethod = loadOptionalClass(cl, "androidx.compose.ui.viewinterop.AndroidView_androidKt")
            ?.declaredMethods?.firstOrNull {
                it.name == "AndroidView" &&
                    it.parameterTypes.size == 6 &&
                    it.parameterTypes[0].name == "kotlin.jvm.functions.Function1" &&
                    it.parameterTypes[1].name == "androidx.compose.ui.Modifier"
            }?.apply { isAccessible = true }

        val boxScopeClass = loadOptionalClass(cl, "androidx.compose.foundation.layout.BoxScopeInstance")
        boxScopeInstance = resolveStaticObjectField(boxScopeClass, "INSTANCE")
        alignMethod = boxScopeClass?.declaredMethods?.firstOrNull {
            it.name == "align" && it.parameterTypes.size == 2
        }
        centerEndAlignment = resolveStaticObjectField(
            loadOptionalClass(cl, "androidx.compose.ui.Alignment\$Companion"),
            "CenterEnd",
        )

        val sizeKtClass = loadOptionalClass(cl, "androidx.compose.foundation.layout.SizeKt")
        sizeMethod = sizeKtClass?.declaredMethods?.firstOrNull {
            it.name.startsWith("size-") &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0].name == "androidx.compose.ui.Modifier" &&
                it.parameterTypes[1] == java.lang.Float.TYPE
        }

        val paddingKtClass = loadOptionalClass(cl, "androidx.compose.foundation.layout.PaddingKt")
        paddingMethod = paddingKtClass?.declaredMethods?.firstOrNull {
            it.name.startsWith("padding-") &&
                it.parameterTypes.size == 5 &&
                it.parameterTypes[0].name == "androidx.compose.ui.Modifier" &&
                it.parameterTypes.drop(1).all { type -> type == java.lang.Float.TYPE }
        }
        paddingModifierMethod = paddingKtClass?.declaredMethods?.firstOrNull {
            it.name.startsWith("padding-") &&
                it.parameterTypes.size == 3 &&
                it.parameterTypes[0].name == "androidx.compose.ui.Modifier" &&
                it.parameterTypes.drop(1).all { type -> type == java.lang.Float.TYPE }
        }

        val colorsClass = loadOptionalClass(cl, CONTAINER_COLORS_CLASS)
        containerColorsClass = colorsClass
        containerColorsCtor2 = colorsClass?.declaredConstructors?.firstOrNull {
            it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == java.lang.Long.TYPE &&
                it.parameterTypes[1] == java.lang.Long.TYPE
        }?.apply { isAccessible = true }
        containerColorsCtor3 = colorsClass?.declaredConstructors?.firstOrNull {
            it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == java.lang.Long.TYPE &&
                it.parameterTypes[1] == java.lang.Long.TYPE &&
                it.parameterTypes[2].name == "kotlin.jvm.internal.DefaultConstructorMarker"
        }?.apply { isAccessible = true }
    }
}
