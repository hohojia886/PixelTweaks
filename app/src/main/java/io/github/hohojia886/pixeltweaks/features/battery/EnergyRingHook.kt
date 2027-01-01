@file:Suppress("DiscouragedApi", "InternalInsetResource")

package io.github.hohojia886.pixeltweaks.features.battery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.system.SystemBatteryState
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Renders a customizable battery energy ring around the device's front camera cutout in SystemUI.
 *
 * Detects DisplayCutout geometry and draws an animated arc indicating battery percentage,
 * charging rainbow pulse, low-battery alert pulse, 3-second unlock glow surge, power save mode tint,
 * and smooth 1-minute rotation.
 */
object EnergyRingHook : FeatureHook {

    override val name = "EnergyRing"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "EnergyRing"

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_CAMERA_ENERGY_RING,
        PreferenceKeys.RING_ONLY_CHARGING,
        PreferenceKeys.ENABLE_RING_ROTATION,
        PreferenceKeys.RING_RADIUS_OFFSET,
        PreferenceKeys.RING_STROKE_WIDTH,
    )

    @Volatile internal var isEnabled = false
    @Volatile internal var ringOnlyCharging = false
    @Volatile internal var ringRotation = false
    @Volatile internal var ringRadiusOffset = 0f
    @Volatile internal var ringStrokeWidth = 2.0f

    @Volatile internal var batteryLevel = 100
    @Volatile internal var isCharging = false
    @Volatile internal var isPowerSaveMode = false
    @Volatile internal var isScreenOn = true

    private val isHooked = AtomicBoolean(false)
    private val receiversRegistered = AtomicBoolean(false)
    @Volatile private var boundAppContext: Context? = null
    @Volatile private var overlayView: EnergyRingView? = null
    @Volatile private var windowManager: WindowManager? = null

    internal val hasAttachedOverlayForTest: Boolean
        get() = overlayView != null

    private val batteryListener: (SystemBatteryState) -> Unit = { state ->
        if (state.level >= 0) {
            batteryLevel = state.level
        }
        isCharging = state.isCharging
        updateOverlayConfig()
    }

    private val screenListener: (Boolean) -> Unit = { screenOn ->
        isScreenOn = screenOn
        overlayView?.post {
            pushConfigToView()
            if (screenOn) {
                overlayView?.triggerUnlockGlowAnimation()
            }
        }
    }

    private val userPresentListener: () -> Unit = {
        overlayView?.post {
            overlayView?.triggerUnlockGlowAnimation()
        }
    }

    private val powerSaveListener: (Boolean) -> Unit = { powerSave ->
        isPowerSaveMode = powerSave
        updateOverlayConfig()
    }

    /**
     * Subscribes to energy ring settings and attaches the overlay window once SystemUI Context is bound.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "EnergyRingHook already installed in ${ctx.packageName}")
            return
        }
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Init", "Initializing EnergyRingHook (enabled=$isEnabled, onlyCharging=$ringOnlyCharging)")

        ctx.settings.observe(WATCHED_KEYS) {
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Settings updated: enabled=$isEnabled, onlyCharging=$ringOnlyCharging, rotation=$ringRotation")
            updateOverlayConfig()
        }

        ctx.runtime.onContextReady { app ->
            boundAppContext = app
            applySettingsSnapshot(ctx.settings)
            registerBatteryAndScreenReceivers(app)
            if (isEnabled) {
                app.mainExecutor.execute {
                    setupOverlayView(app)
                }
            }
        }
    }

    /** Updates volatile fields directly from [settings]. Exposed for tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
        ringOnlyCharging = settings.getBoolean(PreferenceKeys.RING_ONLY_CHARGING)
        ringRotation = settings.getBoolean(PreferenceKeys.ENABLE_RING_ROTATION)
        ringRadiusOffset = settings.getFloat(PreferenceKeys.RING_RADIUS_OFFSET)
        ringStrokeWidth = settings.getFloat(PreferenceKeys.RING_STROKE_WIDTH)
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        SystemUiEventHub.removeBatteryListener(batteryListener)
        SystemUiEventHub.removeScreenListener(screenListener)
        SystemUiEventHub.removeUserPresentListener(userPresentListener)
        SystemUiEventHub.removePowerSaveListener(powerSaveListener)
        isHooked.set(false)
        isEnabled = false
        ringOnlyCharging = false
        ringRotation = false
        ringRadiusOffset = 0f
        ringStrokeWidth = 2.0f
        batteryLevel = 100
        isCharging = false
        isPowerSaveMode = false
        isScreenOn = true
        receiversRegistered.set(false)
        boundAppContext = null
        overlayView = null
        windowManager = null
    }

    private fun registerBatteryAndScreenReceivers(context: Context) {
        if (!receiversRegistered.compareAndSet(false, true)) return
        SystemUiEventHub.ensureRegistered(context)
        isScreenOn = SystemUiEventHub.isScreenOn
        isPowerSaveMode = SystemUiEventHub.isPowerSaveMode
        val currentBattery = SystemUiEventHub.batteryState
        if (currentBattery.level >= 0) {
            batteryLevel = currentBattery.level
        }
        isCharging = currentBattery.isCharging

        SystemUiEventHub.addBatteryListener(batteryListener)
        SystemUiEventHub.addScreenListener(screenListener)
        SystemUiEventHub.addUserPresentListener(userPresentListener)
        SystemUiEventHub.addPowerSaveListener(powerSaveListener)
    }

    private fun getStatusBarHeight(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val heightFromRes = if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
        val density = context.resources.displayMetrics.density
        return if (heightFromRes > 0) heightFromRes else (density * 48f).toInt()
    }

    @SuppressLint("WrongConstant")
    private fun setupOverlayView(context: Context) {
        if (!isEnabled) return
        runCatching {
            if (overlayView != null) {
                pushConfigToView()
                return@runCatching
            }
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@runCatching
            val view = EnergyRingView(context)

            val statusBarHeight = getStatusBarHeight(context)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                statusBarHeight,
                2015,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            wm.addView(view, params)
            windowManager = wm
            overlayView = view
            pushConfigToView()
            Logger.i(TAG, "Success", "EnergyRing overlay view attached successfully")
        }.onFailure { e ->
            overlayView = null
            windowManager = null
            Logger.e(TAG, "Error", "Failed to setup EnergyRing overlay view", e)
        }
    }

    private fun detachOverlayView() {
        val view = overlayView ?: return
        val wm = windowManager
        overlayView = null
        windowManager = null
        if (wm != null) {
            runCatching {
                wm.removeViewImmediate(view)
            }.onFailure {
                runCatching { wm.removeView(view) }
            }
        }
    }

    private fun pushConfigToView() {
        overlayView?.updateConfig(
            enabled = isEnabled,
            screenOn = isScreenOn,
            level = batteryLevel,
            charging = isCharging,
            powerSave = isPowerSaveMode,
            onlyCharge = ringOnlyCharging,
            rotation = ringRotation,
            offsetDp = ringRadiusOffset,
            strokeDp = ringStrokeWidth,
        )
    }

    private fun updateOverlayConfig() {
        val currentView = overlayView
        if (isEnabled) {
            if (currentView != null) {
                currentView.post { pushConfigToView() }
            } else {
                boundAppContext?.let { app ->
                    app.mainExecutor.execute { setupOverlayView(app) }
                }
            }
        } else if (currentView != null) {
            val app = boundAppContext
            if (app != null) {
                app.mainExecutor.execute { detachOverlayView() }
            } else {
                currentView.post { detachOverlayView() }
            }
        }
    }
}
