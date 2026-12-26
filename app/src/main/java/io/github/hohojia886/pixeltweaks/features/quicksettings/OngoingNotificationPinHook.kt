package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.service.notification.StatusBarNotification
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterTransformGuarded
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Prevents ongoing notifications from being accidentally swiped away in SystemUI.
 *
 * Hooks `StatusBarNotification#isNonDismissable()` and returns `true` for ongoing notifications
 * while enabled, preserving native non-dismissable flags untouched.
 */
object OngoingNotificationPinHook : FeatureHook {

    override val name = "OngoingNotificationPin"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "Interface"

    private val isHooked = AtomicBoolean(false)

    @Volatile
    internal var isEnabled: Boolean = false

    /**
     * Installs the guarded post-proceed transformer on `StatusBarNotification#isNonDismissable()`.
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
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Setting [enable_pin_ongoing_notifications] updated to $isEnabled")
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

    /** Updates volatile state directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = false
    }
}
