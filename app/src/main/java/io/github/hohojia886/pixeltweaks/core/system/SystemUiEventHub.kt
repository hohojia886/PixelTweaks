package io.github.hohojia886.pixeltweaks.core.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Snapshot of device battery level and charging status broadcast within SystemUI.
 *
 * @property level Battery percentage in the range `0..100`, or `-1` before the first sticky/live read.
 * @property isCharging `true` when charging or full/plugged according to [BatteryManager] semantics.
 * @property status Raw [BatteryManager.EXTRA_STATUS] value.
 * @property plugged Raw [BatteryManager.EXTRA_PLUGGED] bitmask.
 */
data class SystemBatteryState(
    val level: Int = -1,
    val isCharging: Boolean = false,
    val status: Int = BatteryManager.BATTERY_STATUS_UNKNOWN,
    val plugged: Int = 0,
)

/**
 * Shared SystemUI broadcast hub that multiplexes screen, user-present, and battery broadcasts
 * through a single registered receiver instead of registering redundant per-feature receivers.
 */
object SystemUiEventHub {

    private const val TAG = "SystemUiEventHub"

    private val registered = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var registeredReceiver: BroadcastReceiver? = null

    @Volatile
    var isScreenOn: Boolean = true
        private set

    @Volatile
    var isPowerSaveMode: Boolean = false
        private set

    @Volatile
    var batteryState: SystemBatteryState = SystemBatteryState()
        private set

    private val screenListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val userPresentListeners = CopyOnWriteArrayList<() -> Unit>()
    private val batteryListeners = CopyOnWriteArrayList<(SystemBatteryState) -> Unit>()
    private val powerSaveListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    /**
     * Registers the unified SystemUI broadcast receiver once per process and seeds initial
     * screen, power-save, and sticky battery states so late-binding hooks receive accurate values immediately.
     */
    fun ensureRegistered(context: Context) {
        val targetContext = context.applicationContext ?: context
        if (!registered.compareAndSet(false, true)) {
            if (batteryState.level < 0) {
                probeInitialBattery(targetContext)
            }
            return
        }
        appContext = targetContext

        // Query initial interactive and power-save state from PowerManager before live broadcasts arrive.
        runCatching {
            val powerManager = targetContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (powerManager != null) {
                isScreenOn = powerManager.isInteractive
                isPowerSaveMode = powerManager.isPowerSaveMode
            }
        }.onFailure { throwable ->
            Logger.d(TAG, "InitProbe", "PowerManager interactive/powersave probe skipped: ${throwable.message}")
        }

        probeInitialBattery(targetContext)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent != null) {
                    handleIntent(intent, ctx)
                }
            }
        }

        runCatching {
            // System and privileged framework broadcasts (screen, unlock, battery) can originate from
            // AID/privileged senders outside the system UID, so RECEIVER_EXPORTED is required on Android 14+.
            targetContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            registeredReceiver = receiver
            Logger.i(TAG, "HookInit", "Registered unified SystemUiEventHub receiver")
        }.onFailure { throwable ->
            registered.set(false)
            Logger.e(TAG, "Error", "Failed to register SystemUiEventHub receiver: ${throwable.message}", throwable)
        }
    }

    private fun probeInitialBattery(targetContext: Context) {
        runCatching {
            val stickyBattery = targetContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
            if (stickyBattery != null) {
                val parsed = parseBatteryIntent(stickyBattery)
                if (parsed.level >= 0) {
                    dispatchBatteryState(parsed)
                    return
                }
            }
        }.onFailure { throwable ->
            Logger.d(TAG, "InitProbe", "Sticky battery probe skipped: ${throwable.message}")
        }

        // Fall back to BatteryManager properties if Direct Boot startup has not emitted a sticky broadcast yet.
        runCatching {
            val bm = targetContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return
            val capacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val status = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
            val isCharging = bm.isCharging ||
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (capacity in 0..100) {
                dispatchBatteryState(
                    SystemBatteryState(
                        level = capacity,
                        isCharging = isCharging,
                        status = if (status > 0) status else BatteryManager.BATTERY_STATUS_UNKNOWN,
                        plugged = batteryState.plugged,
                    ),
                )
            }
        }.onFailure { throwable ->
            Logger.d(TAG, "InitProbe", "BatteryManager fallback probe skipped: ${throwable.message}")
        }
    }

    /**
     * Subscribes [listener] to screen power transitions (`true` = interactive, `false` = off).
     * Duplicate registrations of the same listener instance are ignored.
     */
    fun addScreenListener(listener: (Boolean) -> Unit) {
        screenListeners.addIfAbsent(listener)
    }

    /**
     * Unsubscribes [listener] from screen power transitions.
     */
    fun removeScreenListener(listener: (Boolean) -> Unit) {
        screenListeners.remove(listener)
    }

    /**
     * Subscribes [listener] to [Intent.ACTION_USER_PRESENT] keyguard-unlock events.
     */
    fun addUserPresentListener(listener: () -> Unit) {
        userPresentListeners.addIfAbsent(listener)
    }

    /**
     * Unsubscribes [listener] from [Intent.ACTION_USER_PRESENT] events.
     */
    fun removeUserPresentListener(listener: () -> Unit) {
        userPresentListeners.remove(listener)
    }

    /**
     * Subscribes [listener] to deduplicated battery percentage and charging transitions.
     */
    fun addBatteryListener(listener: (SystemBatteryState) -> Unit) {
        batteryListeners.addIfAbsent(listener)
    }

    /**
     * Unsubscribes [listener] from battery updates.
     */
    fun removeBatteryListener(listener: (SystemBatteryState) -> Unit) {
        batteryListeners.remove(listener)
    }

    /**
     * Subscribes [listener] to deduplicated device power-save mode transitions.
     */
    fun addPowerSaveListener(listener: (Boolean) -> Unit) {
        powerSaveListeners.addIfAbsent(listener)
    }

    /**
     * Unsubscribes [listener] from power-save updates.
     */
    fun removePowerSaveListener(listener: (Boolean) -> Unit) {
        powerSaveListeners.remove(listener)
    }

    /**
     * Parses a system broadcast [intent] and dispatches updated state to registered listeners.
     */
    internal fun handleIntent(intent: Intent, context: Context? = appContext) {
        when (intent.action) {
            Intent.ACTION_SCREEN_ON -> dispatchScreenState(true)
            Intent.ACTION_SCREEN_OFF -> dispatchScreenState(false)
            Intent.ACTION_USER_PRESENT -> dispatchUserPresent()
            Intent.ACTION_BATTERY_CHANGED -> {
                val parsed = parseBatteryIntent(intent)
                dispatchBatteryState(parsed)
            }
            Intent.ACTION_POWER_CONNECTED -> {
                val current = batteryState
                if (!current.isCharging) {
                    dispatchBatteryState(current.copy(isCharging = true))
                }
            }
            Intent.ACTION_POWER_DISCONNECTED -> {
                val current = batteryState
                if (current.isCharging) {
                    dispatchBatteryState(
                        current.copy(
                            isCharging = false,
                            status = BatteryManager.BATTERY_STATUS_DISCHARGING,
                            plugged = 0,
                        ),
                    )
                }
            }
            PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                val powerManager = (context ?: appContext)?.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val next = powerManager?.isPowerSaveMode ?: !isPowerSaveMode
                dispatchPowerSaveState(next)
            }
        }
    }

    /**
     * Extracts normalized battery level and charging flags from an [Intent.ACTION_BATTERY_CHANGED] intent.
     */
    internal fun parseBatteryIntent(intent: Intent): SystemBatteryState {
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val rawScale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val normalizedLevel = if (rawLevel >= 0 && rawScale > 0) {
            ((rawLevel * 100f) / rawScale).toInt().coerceIn(0, 100)
        } else {
            batteryState.level
        }
        val status = intent.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN,
        )
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return SystemBatteryState(
            level = normalizedLevel,
            isCharging = isCharging,
            status = status,
            plugged = plugged,
        )
    }

    internal fun dispatchScreenStateForTest(screenOn: Boolean) {
        dispatchScreenState(screenOn)
    }

    internal fun dispatchBatteryStateForTest(state: SystemBatteryState) {
        dispatchBatteryState(state)
    }

    internal fun dispatchPowerSaveForTest(powerSave: Boolean) {
        dispatchPowerSaveState(powerSave)
    }

    internal fun dispatchUserPresentForTest() {
        dispatchUserPresent()
    }

    /**
     * Clears receiver state and all registered listeners for deterministic unit test isolation.
     */
    internal fun resetForTest() {
        val receiver = registeredReceiver
        val ctx = appContext
        if (receiver != null && ctx != null) {
            runCatching { ctx.unregisterReceiver(receiver) }.onFailure { throwable ->
                Logger.d(TAG, "Cleanup", "Test unregister skipped: ${throwable.message}")
            }
        }
        registeredReceiver = null
        appContext = null
        registered.set(false)
        isScreenOn = true
        isPowerSaveMode = false
        batteryState = SystemBatteryState()
        screenListeners.clear()
        userPresentListeners.clear()
        batteryListeners.clear()
        powerSaveListeners.clear()
    }

    private fun dispatchScreenState(screenOn: Boolean) {
        if (isScreenOn == screenOn) return
        isScreenOn = screenOn
        for (listener in screenListeners) {
            runCatching { listener(screenOn) }.onFailure { throwable ->
                Logger.e(TAG, "Error", "Screen listener failure: ${throwable.message}", throwable)
            }
        }
    }

    private fun dispatchUserPresent() {
        for (listener in userPresentListeners) {
            runCatching { listener() }.onFailure { throwable ->
                Logger.e(TAG, "Error", "User-present listener failure: ${throwable.message}", throwable)
            }
        }
    }

    private fun dispatchBatteryState(next: SystemBatteryState) {
        if (batteryState == next) return
        batteryState = next
        for (listener in batteryListeners) {
            runCatching { listener(next) }.onFailure { throwable ->
                Logger.e(TAG, "Error", "Battery listener failure: ${throwable.message}", throwable)
            }
        }
    }

    private fun dispatchPowerSaveState(powerSave: Boolean) {
        if (isPowerSaveMode == powerSave) return
        isPowerSaveMode = powerSave
        for (listener in powerSaveListeners) {
            runCatching { listener(powerSave) }.onFailure { throwable ->
                Logger.e(TAG, "Error", "Power-save listener failure: ${throwable.message}", throwable)
            }
        }
    }
}
