package io.github.hohojia886.pixeltweaks.features.battery

import android.os.Handler
import android.os.Looper
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.ComposeRecompositionBridge
import io.github.hohojia886.pixeltweaks.core.ui.StatusBarTintManager
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Facade coordinating standalone right-side status bar battery percentage replacement inside SystemUI
 * on Android 17 CP3A/CP4A builds.
 *
 * Delegates responsibilities across:
 * - [ComposeRecompositionBridge] for R8-resilient reactive Compose recomposition.
 * - [BatteryStateController] for battery intents, tinting, and charging rainbow pulse animation.
 * - [StockBatterySuppressor] for hiding stock battery icons in `UnifiedBatteryKt` while preserving QS header battery.
 * - [BatteryPercentViewInjector] for right-side TextView injection and atomic same-frame visibility sync.
 */
object BatteryPercentHook : FeatureHook {

    override val name = "BatteryPercent"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "Battery"
    internal const val VIEW_TAG = "PX_RIGHT_BATTERY_PERCENT_TAG"

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isEnabled = false

    private val mainHandler = Handler(Looper.getMainLooper())

    internal val composeBridge = ComposeRecompositionBridge(TAG)

    internal val stateController: BatteryStateController = BatteryStateController(
        logTag = TAG,
        mainHandler = mainHandler,
        onTextChanged = { text, color -> viewInjector.updatePercentText(text, color) },
        onColorChanged = { color -> viewInjector.updatePercentTextColors(color) },
        isEnabledProvider = { isEnabled },
    )

    internal val suppressor: StockBatterySuppressor = StockBatterySuppressor(
        logTag = TAG,
        mainHandler = mainHandler,
        composeBridge = composeBridge,
        isEnabledProvider = { isEnabled },
        onComposeFrameSync = { viewInjector.flushPendingVisibility() },
        featureName = name,
    )

    internal val viewInjector: BatteryPercentViewInjector = BatteryPercentViewInjector(
        logTag = TAG,
        viewTag = VIEW_TAG,
        mainHandler = mainHandler,
        isEnabledProvider = { isEnabled },
        percentTextProvider = { stateController.currentPercentText },
        textColorProvider = { stateController.getEffectiveTextColor() },
        featureName = name,
    )

    /**
     * Installs battery percentage replacement hooks inside SystemUI and subscribes to live setting updates.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "BatteryPercentHook already installed in ${ctx.packageName}")
            return
        }
        isEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)
        Logger.i(TAG, "Init", "Initializing BatteryPercentHook (enabled=$isEnabled)")

        composeBridge.initialize(ctx.classLoader)

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)) {
            val newEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)
            if (newEnabled == isEnabled) {
                Logger.d(TAG, "Sync", "Ignoring redundant battery percent sync: $newEnabled")
                return@observe
            }
            isEnabled = newEnabled
            Logger.i(TAG, "Sync", "Setting [enable_statusbar_battery_percent] updated to $isEnabled")
            stateController.syncAnimationState()
            updateViewVisibility()
        }

        ctx.runtime.onContextReady { app ->
            stateController.registerReceiver(app)
            val reconciledEnabled = ctx.settings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)
            if (reconciledEnabled != isEnabled) {
                isEnabled = reconciledEnabled
                Logger.i(TAG, "Sync", "Context ready refresh: statusbarBatteryPercent=$isEnabled")
                stateController.syncAnimationState()
                updateViewVisibility()
            } else {
                stateController.syncAnimationState()
            }
        }

        suppressor.installHooks(ctx.module, ctx.classLoader)
        viewInjector.installHooks(ctx.module, ctx.classLoader)

        StatusBarTintManager.register(ctx.module, ctx.classLoader) { tint ->
            stateController.applyTint(tint)
        }

        viewInjector.runOnMainThread {
            suppressor.refreshAll()
        }
    }

    /**
     * Triggers an immediate synchronized refresh of percentage TextView visibility and stock battery suppression.
     */
    internal fun updateViewVisibility() {
        viewInjector.updateViewVisibility(
            hasComposeBridge = composeBridge.isAvailable(),
            refreshStockBattery = { suppressor.refreshAll() },
        )
    }

    /** Resets singleton hook state, views, controller, and Compose bridge for deterministic unit tests. */
    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = false
        viewInjector.pendingPercentVisibilitySync.set(false)
        viewInjector.trackedPercentTextViews.clear()
        suppressor.clearShadeHeaderTracking()
        stateController.resetForTest()
        composeBridge.resetForTest()
    }
}
