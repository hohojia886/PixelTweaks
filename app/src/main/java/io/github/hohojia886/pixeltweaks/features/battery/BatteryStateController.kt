package io.github.hohojia886.pixeltweaks.features.battery

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.hohojia886.pixeltweaks.core.system.SystemBatteryState
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.hohojia886.pixeltweaks.core.ui.BatteryColorManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks system battery level, charging state, power save mode, screen power state, and status bar tint.
 *
 * Delegates system broadcasts through [SystemUiEventHub], runs a 30 FPS LTPO-throttled rainbow
 * pulse pacer only when the feature is enabled while charging with the screen on, and dispatches
 * formatted percentage text and computed text color callbacks to UI consumers.
 *
 * @param logTag Logger subsystem tag.
 * @param mainHandler Main-looper [Handler] used for animation pacer lifecycle management.
 * @param onTextChanged Callback invoked whenever the formatted battery percentage string updates.
 * @param onColorChanged Callback invoked whenever the computed effective text color updates.
 * @param isEnabledProvider Supplies whether status bar battery percentage display is enabled.
 */
internal class BatteryStateController(
    private val logTag: String,
    private val mainHandler: Handler,
    private val onTextChanged: (text: String, color: Int) -> Unit,
    private val onColorChanged: (color: Int) -> Unit,
    private val isEnabledProvider: () -> Boolean = { true },
) {

    private companion object {
        private const val PULSE_INTERVAL_MS = 33L
        private const val PULSE_PERIOD_MS = 3000L
    }

    @Volatile var currentPercentText: String = ""
        private set

    @Volatile private var currentTint: Int = Color.WHITE
    @Volatile private var currentLevel: Int = 100
    @Volatile private var isCharging: Boolean = false
    @Volatile private var isPowerSaveMode: Boolean = false
    @Volatile private var isScreenOn: Boolean = true
    @Volatile private var animHue: Float = 0f

    private val receiverRegistered = AtomicBoolean(false)
    @Volatile private var pulseRunning: Boolean = false

    internal val isPulsingForTest: Boolean
        get() = pulseRunning

    private val syncPulseRunnable = Runnable { syncAnimationStateOnMain() }

    private val pulseRunnable = object : Runnable {
        override fun run() {
            if (!shouldAnimatePulse()) {
                syncAnimationStateOnMain()
                return
            }
            val now = SystemClock.uptimeMillis()
            animHue = ((now % PULSE_PERIOD_MS) / PULSE_PERIOD_MS.toFloat()) * 360f
            onColorChanged(getEffectiveTextColor())
            mainHandler.postDelayed(this, PULSE_INTERVAL_MS)
        }
    }

    private val screenListener: (Boolean) -> Unit = { screenOn ->
        isScreenOn = screenOn
        syncAnimationState()
    }

    private val batteryListener: (SystemBatteryState) -> Unit = { state ->
        handleBatteryState(state, forcePulseSync = false)
    }

    private val powerSaveListener: (Boolean) -> Unit = { powerSave ->
        isPowerSaveMode = powerSave
        onColorChanged(getEffectiveTextColor())
    }

    /**
     * Computes final text color using system tint, charging animation hue, power save mode, and battery level.
     *
     * @return ARGB color integer for the status bar percentage indicator.
     */
    fun getEffectiveTextColor(): Int {
        return BatteryColorManager.getPercentTextColor(
            isCharging,
            isPowerSaveMode,
            currentLevel,
            animHue,
            currentTint,
        )
    }

    /**
     * Updates the active status bar icon tint and notifies color observers.
     *
     * @param tint Resolved status bar foreground tint color.
     */
    fun applyTint(tint: Int) {
        currentTint = tint
        onColorChanged(getEffectiveTextColor())
    }

    /**
     * Subscribes to system battery, screen power, and power save mode updates through [SystemUiEventHub]
     * and seeds initial cached state.
     *
     * @param context SystemUI application [Context].
     */
    fun registerReceiver(context: Context) {
        if (!receiverRegistered.compareAndSet(false, true)) return
        SystemUiEventHub.ensureRegistered(context)
        isScreenOn = SystemUiEventHub.isScreenOn
        isPowerSaveMode = SystemUiEventHub.isPowerSaveMode

        SystemUiEventHub.addBatteryListener(batteryListener)
        SystemUiEventHub.addScreenListener(screenListener)
        SystemUiEventHub.addPowerSaveListener(powerSaveListener)

        handleBatteryState(SystemUiEventHub.batteryState, forcePulseSync = true)
    }

    /**
     * Synchronizes the charging rainbow pulse pacer against current feature enablement,
     * charging state, and screen power state. Confines state mutation to [mainHandler]'s looper.
     */
    internal fun syncAnimationState() {
        if (Looper.myLooper() == mainHandler.looper) {
            mainHandler.removeCallbacks(syncPulseRunnable)
            syncAnimationStateOnMain()
        } else {
            mainHandler.removeCallbacks(syncPulseRunnable)
            mainHandler.post(syncPulseRunnable)
        }
    }

    /** Resets listener registration and pulse pacer state for unit testing. */
    internal fun resetForTest() {
        SystemUiEventHub.removeBatteryListener(batteryListener)
        SystemUiEventHub.removeScreenListener(screenListener)
        SystemUiEventHub.removePowerSaveListener(powerSaveListener)
        receiverRegistered.set(false)
        pulseRunning = false
        mainHandler.removeCallbacks(syncPulseRunnable)
        mainHandler.removeCallbacks(pulseRunnable)
        currentLevel = 100
        currentPercentText = ""
        currentTint = Color.WHITE
        isCharging = false
        isPowerSaveMode = false
        isScreenOn = true
        animHue = 0f
    }

    internal fun handleBatteryState(state: SystemBatteryState, forcePulseSync: Boolean = false) {
        val newCharging = state.isCharging
        val chargingChanged = newCharging != isCharging
        if (chargingChanged) {
            isCharging = newCharging
        }
        val effectiveColor = getEffectiveTextColor()
        if (state.level >= 0) {
            currentLevel = state.level
            currentPercentText = "$currentLevel%"
            onTextChanged(currentPercentText, effectiveColor)
        } else if (chargingChanged || forcePulseSync) {
            onColorChanged(effectiveColor)
        }
        if (forcePulseSync || chargingChanged) {
            syncAnimationState()
        }
    }

    private fun shouldAnimatePulse(): Boolean = isEnabledProvider() && isCharging && isScreenOn

    private fun syncAnimationStateOnMain() {
        if (shouldAnimatePulse()) {
            if (!pulseRunning) {
                pulseRunning = true
                mainHandler.removeCallbacks(pulseRunnable)
                mainHandler.post(pulseRunnable)
            }
        } else {
            val wasRunning = pulseRunning
            pulseRunning = false
            mainHandler.removeCallbacks(pulseRunnable)
            if (wasRunning) {
                onColorChanged(getEffectiveTextColor())
            }
        }
    }
}
