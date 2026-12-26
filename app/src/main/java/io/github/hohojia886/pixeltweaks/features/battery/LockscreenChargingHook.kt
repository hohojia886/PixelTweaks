package io.github.hohojia886.pixeltweaks.features.battery

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.view.View
import android.widget.TextView
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterTransformGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Appends live charging telemetry (`W • V • A • °C`) below the native bottom lockscreen
 * charging indication text inside SystemUI without requiring Root or background polling.
 *
 * Primarily hooks `KeyguardIndicationControllerGoogle#computePowerIndication()` (falling back to
 * AOSP `KeyguardIndicationController`, then `KeyguardIndicationRotateTextViewController`).
 * Relaxes `TextView.maxLines` while active and restores original line limits when disabled.
 */
object LockscreenChargingHook : FeatureHook {

    override val name = "LockscreenCharging"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "Battery"
    private const val GOOGLE_CONTROLLER =
        "com.google.android.systemui.statusbar.KeyguardIndicationControllerGoogle"
    private const val AOSP_CONTROLLER =
        "com.android.systemui.statusbar.KeyguardIndicationController"
    private const val ROTATE_CONTROLLER =
        "com.android.systemui.keyguard.KeyguardIndicationRotateTextViewController"
    private const val KEYGUARD_INDICATION =
        "com.android.systemui.keyguard.KeyguardIndication"
    private const val INDICATION_TYPE_BATTERY = 3

    private const val MICRO_TO_UNIT = 1_000_000.0
    private const val MILLI_TO_UNIT = 1_000.0
    private const val TENTHS_TO_UNIT = 10.0

    private val isHooked = AtomicBoolean(false)

    @Volatile
    internal var isEnabled: Boolean = false

    private val trackedMaxLines = WeakHashMap<TextView, Int>()

    @Volatile
    private var lastControllerRef: WeakReference<Any>? = null

    @Volatile
    private var cachedUpdateIndicationMethod: Method? = null

    /**
     * Installs charging indication hooks on SystemUI keyguard indication controllers.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "LockscreenChargingHook already installed in ${ctx.packageName}")
            return
        }

        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Started", "Initializing LockscreenChargingHook (enabled=$isEnabled)")

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)) {
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Setting [enable_lockscreen_charging_details] updated to $isEnabled")
            refreshTrackedIndicationViews()
            requestControllerIndicationRefresh()
        }

        val health = FeatureHealthGuard.handleFor(name)
        if (!installPrimaryControllerHook(ctx, health)) {
            installRotateControllerFallbackHook(ctx, health)
        }
    }

    private fun installPrimaryControllerHook(
        ctx: HookContext,
        health: io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle,
    ): Boolean {
        val controllerClass = loadOptionalClass(ctx.classLoader, GOOGLE_CONTROLLER)
            ?: loadOptionalClass(ctx.classLoader, AOSP_CONTROLLER)
            ?: return false

        val computeMethod = findMethod(controllerClass, "computePowerIndication")
            ?.takeUnless { Modifier.isAbstract(it.modifiers) }
        if (computeMethod == null) {
            Logger.d(TAG, "Probe", "${controllerClass.simpleName}#computePowerIndication absent or abstract")
            return false
        }

        val contextField = findField(controllerClass, "mContext")
        if (contextField == null) {
            Logger.d(TAG, "Probe", "${controllerClass.simpleName}.mContext field absent")
            return false
        }
        val lockScreenViewField = findField(controllerClass, "mLockScreenIndicationView")
        val topViewField = findField(controllerClass, "mTopIndicationView")
        cachedUpdateIndicationMethod = findMethod(
            controllerClass,
            "updateDeviceEntryIndication",
            Boolean::class.javaPrimitiveType!!,
        )

        ctx.module.hookAfterTransformGuarded(computeMethod, health) { chain, result ->
            val controller = chain.thisObject
            if (controller != null && lastControllerRef?.get() !== controller) {
                lastControllerRef = WeakReference(controller)
            }

            if (controller != null) {
                (lockScreenViewField?.get(controller) as? TextView)?.let(::syncIndicationViewMaxLines)
                (topViewField?.get(controller) as? TextView)?.let(::syncIndicationViewMaxLines)
            }

            if (!isEnabled || result !is String || result.isBlank()) {
                return@hookAfterTransformGuarded result
            }

            val hostContext = resolveHostContext(controller?.let(contextField::get))
                ?: return@hookAfterTransformGuarded result
            val details = readChargingDetails(hostContext)
            appendChargingDetails(result, details)
        }

        Logger.i(TAG, "Active", "Hooked ${controllerClass.simpleName}#computePowerIndication")
        return true
    }

    private fun installRotateControllerFallbackHook(
        ctx: HookContext,
        health: io.github.hohojia886.pixeltweaks.core.xposed.FeatureCircuitHandle,
    ) {
        val rotateClass = loadOptionalClass(ctx.classLoader, ROTATE_CONTROLLER) ?: return
        val indicationClass = loadOptionalClass(ctx.classLoader, KEYGUARD_INDICATION) ?: return

        val updateMethod = findMethod(
            rotateClass,
            "updateIndication",
            Int::class.javaPrimitiveType!!,
            indicationClass,
            Boolean::class.javaPrimitiveType!!,
        )
        val viewField = findField(rotateClass, "mView")
        val messageField = findField(indicationClass, "mMessage")

        if (updateMethod == null || viewField == null || messageField == null) {
            Logger.d(TAG, "Probe", "KeyguardIndicationRotateTextViewController fallback members absent")
            return
        }

        ctx.module.hookBeforeGuarded(updateMethod, health) { chain ->
            val viewObj = viewField.get(chain.thisObject)
            (viewObj as? TextView)?.let(::syncIndicationViewMaxLines)

            if (!isEnabled || chain.args.getOrNull(0) != INDICATION_TYPE_BATTERY) {
                return@hookBeforeGuarded
            }
            val indication = chain.args.getOrNull(1) ?: return@hookBeforeGuarded
            val message = messageField.get(indication) as? CharSequence ?: return@hookBeforeGuarded
            if (message.isBlank()) return@hookBeforeGuarded

            val hostContext = (viewObj as? View)?.context ?: return@hookBeforeGuarded
            val details = readChargingDetails(hostContext) ?: return@hookBeforeGuarded
            val updated = appendChargingDetails(message.toString(), details)
            if (updated != message.toString()) {
                messageField.set(indication, SpannableStringBuilder(message).append('\n').append(details))
            }
        }

        Logger.i(TAG, "Active", "Hooked KeyguardIndicationRotateTextViewController#updateIndication fallback")
    }

    private fun loadOptionalClass(classLoader: ClassLoader, name: String): Class<*>? {
        return runCatching {
            classLoader.loadClass(name)
        }.onFailure { throwable ->
            if (throwable is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Optional keyguard class absent: $name")
            } else {
                Logger.e(TAG, "Error", "Failed loading keyguard class: $name", throwable)
            }
        }.getOrNull()
    }

    private fun resolveHostContext(rawOwnerContext: Any?): Context? = when (rawOwnerContext) {
        is Context -> rawOwnerContext
        is View -> rawOwnerContext.context
        else -> null
    }

    private fun refreshTrackedIndicationViews() {
        val views = synchronized(trackedMaxLines) { trackedMaxLines.keys.toList() }
        views.forEach(::syncIndicationViewMaxLines)
    }

    private fun requestControllerIndicationRefresh() {
        val controller = lastControllerRef?.get() ?: return
        val method = cachedUpdateIndicationMethod ?: return
        val invokeRefresh = Runnable {
            runCatching {
                method.invoke(controller, false)
            }.onFailure { throwable ->
                Logger.d(TAG, "Probe", "Failed requesting live keyguard indication refresh: ${throwable.message}")
            }
        }
        val mainLooper = Looper.getMainLooper()
        if (mainLooper != null && Looper.myLooper() != mainLooper) {
            Handler(mainLooper).post(invokeRefresh)
        } else {
            invokeRefresh.run()
        }
    }

    /**
     * Expands `maxLines` to [Int.MAX_VALUE] when enabled and restores the original stock value
     * once disabled. Views are never modified if the feature has never been enabled for them.
     *
     * @param view Lockscreen indication [TextView] to update.
     */
    internal fun syncIndicationViewMaxLines(view: TextView) {
        val update = Runnable {
            try {
                if (isEnabled) {
                    val stockMaxLines = synchronized(trackedMaxLines) {
                        trackedMaxLines.getOrPut(view) { view.maxLines }
                    }
                    if (view.maxLines != Int.MAX_VALUE) {
                        view.maxLines = Int.MAX_VALUE
                    }
                    Logger.d(TAG, "Active") { "Expanded indication view maxLines (stock=$stockMaxLines)" }
                } else {
                    val stockMaxLines = synchronized(trackedMaxLines) {
                        trackedMaxLines[view]
                    } ?: return@Runnable
                    if (view.maxLines != stockMaxLines) {
                        view.maxLines = stockMaxLines
                    }
                }
            } catch (e: Exception) {
                Logger.e(TAG, "Error", "Failed updating indication TextView maxLines", e)
            } catch (e: LinkageError) {
                Logger.e(TAG, "Error", "Linkage error updating indication TextView maxLines", e)
            }
        }

        val currentLooper = Looper.myLooper()
        val viewLooper = view.handler?.looper
        if (currentLooper != null && (currentLooper == viewLooper || currentLooper == Looper.getMainLooper())) {
            update.run()
        } else {
            view.post(update)
        }
    }

    /**
     * Reads live battery current, voltage, and temperature from [BatteryManager] and the sticky
     * [Intent.ACTION_BATTERY_CHANGED] broadcast without requiring Root.
     *
     * @param context Host SystemUI [Context].
     * @return Formatted charging telemetry line, or `null` if required battery metrics are unavailable.
     */
    internal fun readChargingDetails(context: Context): String? {
        return runCatching {
            val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return@runCatching null
            val batteryManager = context.getSystemService(BatteryManager::class.java)
                ?: return@runCatching null
            val currentUa = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val voltageMv = batteryIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            val tempTenths = batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            formatChargingDetails(currentUa, voltageMv, tempTenths)
        }.onFailure { throwable ->
            Logger.e(TAG, "Error", "Failed reading live charging details", throwable)
        }.getOrNull()
    }

    /**
     * Formats battery readings into `W • V • A • °C` (or `W • V • A` when temperature is absent).
     * Widens microamps to [Long] before [abs] to prevent overflow on [Int.MIN_VALUE] sentinel values.
     *
     * @param currentMicroAmps Instantaneous current from [BatteryManager.BATTERY_PROPERTY_CURRENT_NOW].
     * @param voltageMilliVolts Battery voltage in millivolts from [BatteryManager.EXTRA_VOLTAGE].
     * @param tempTenthsCelsius Battery temperature in tenths of a degree Celsius.
     * @return Formatted single-line telemetry string, or `null` if current or voltage is invalid.
     */
    internal fun formatChargingDetails(
        currentMicroAmps: Int,
        voltageMilliVolts: Int,
        tempTenthsCelsius: Int,
    ): String? {
        if (currentMicroAmps == Int.MIN_VALUE || voltageMilliVolts <= 0) return null
        val amps = abs(currentMicroAmps.toLong()) / MICRO_TO_UNIT
        val volts = voltageMilliVolts / MILLI_TO_UNIT
        val watts = amps * volts
        return if (tempTenthsCelsius in -1000..1500) {
            String.format(
                Locale.US,
                "%.1f W \u2022 %.2f V \u2022 %.2f A \u2022 %.1f \u00B0C",
                watts,
                volts,
                amps,
                tempTenthsCelsius / TENTHS_TO_UNIT,
            )
        } else {
            String.format(
                Locale.US,
                "%.1f W \u2022 %.2f V \u2022 %.2f A",
                watts,
                volts,
                amps,
            )
        }
    }

    /**
     * Appends [details] on a new line beneath [baseText] while avoiding duplicate appends.
     *
     * @param baseText Original lockscreen power indication string.
     * @param details Formatted telemetry line from [formatChargingDetails].
     * @return Combined two-line (or multi-line) indication string, or [baseText] unchanged.
     */
    internal fun appendChargingDetails(baseText: String, details: String?): String {
        if (!isEnabled || baseText.isBlank() || details.isNullOrBlank()) return baseText
        if (baseText.contains(" W \u2022 ")) return baseText
        return "$baseText\n$details"
    }

    /** Updates volatile state directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = false
        synchronized(trackedMaxLines) {
            trackedMaxLines.clear()
        }
        lastControllerRef = null
        cachedUpdateIndicationMethod = null
    }
}
