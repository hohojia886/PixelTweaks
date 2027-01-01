@file:Suppress("DiscouragedPrivateApi", "PrivateApi")

package io.github.hohojia886.pixeltweaks.features.security

import android.content.Context
import android.os.IBinder
import android.provider.Settings
import android.view.Display
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.DensityUtils
import java.lang.reflect.Method

/**
 * Manages forced display density switching for Tablet Mode inside `system_server`.
 *
 * Uses reflective `IWindowManager` calls (`setForcedDisplayDensityForUser` / `clearForcedDisplayDensityForUser`)
 * with a `Settings.Secure` (`display_density_forced`) fallback, while preventing redundant full-sync overwrites.
 */
internal object TabletModeDpiController {

    private const val TAG = "Density"

    @Volatile internal var appliedTabletMode: Boolean? = null
    @Volatile private var cachedWms: Any? = null
    @Volatile private var cachedSetDpiMethod: Method? = null
    @Volatile private var cachedClearDpiMethod: Method? = null

    /**
     * Determines the appropriate action for forced display density configuration.
     * Prevents race conditions during full settings synchronization where an unchanged tablet mode
     * setting might unintentionally overwrite manual display density changes or reset display scale.
     *
     * @param isFullSync True if triggered by a full settings sync, false if triggered by an individual toggle.
     * @param requested Desired state of the tablet mode toggle from preferences.
     * @param applied Last successfully applied tablet mode state in the current process, or null if uninitialized.
     * @return `true` to apply tablet density, `false` to clear forced density back to default, or `null` if no action is needed.
     */
    internal fun decideDensityAction(isFullSync: Boolean, requested: Boolean, applied: Boolean?): Boolean? {
        if (!isFullSync) return requested
        if (requested && applied != true) return true
        if (!requested && applied == true) return false
        return null
    }

    /**
     * Evaluates the requested tablet mode state and applies display density changes only when necessary.
     *
     * @param context SystemServer [Context] used to read display metrics and update settings.
     * @param isFullSync True if invoked from an initial or full-sync pass; false for an explicit user toggle.
     * @param requested Desired tablet mode toggle value.
     */
    fun applyIfNeeded(context: Context, isFullSync: Boolean, requested: Boolean) {
        val action = decideDensityAction(isFullSync, requested, appliedTabletMode) ?: return
        updateSystemServerDensity(context, action)
    }

    /** Computes target tablet DPI from maximum physical display metrics with displayMetrics fallback. */
    internal fun computeTargetTabletDpi(context: Context): Int {
        val realMinPx = DensityUtils.getRealMinPx(context)
        val minPx = if (realMinPx > 0) {
            realMinPx
        } else {
            val dm = context.resources.displayMetrics
            minOf(dm.widthPixels, dm.heightPixels)
        }
        return DensityUtils.calculateTabletDpi(minPx)
    }

    internal var windowManagerProviderForTest: (() -> Any?)? = null

    internal fun resetForTest() {
        appliedTabletMode = null
        cachedWms = null
        cachedSetDpiMethod = null
        cachedClearDpiMethod = null
        windowManagerProviderForTest = null
    }

    private fun getIWindowManager(): Any? {
        windowManagerProviderForTest?.let { return it() }
        if (cachedWms != null) return cachedWms
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getDeclaredMethod("getService", String::class.java)
            val binder = getService.invoke(null, "window") as IBinder
            val iwmClass = Class.forName("android.view.IWindowManager" + '$' + "Stub")
            val asInterface = iwmClass.getDeclaredMethod("asInterface", IBinder::class.java)
            val wms = asInterface.invoke(null, binder)
            cachedWms = wms
            wms
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed resolving IWindowManager proxy via ServiceManager", e)
        }.getOrNull()
    }

    private fun updateSystemServerDensity(context: Context, enabled: Boolean) {
        val intType = Int::class.javaPrimitiveType
        val iwmSucceeded = runCatching {
            val wms = getIWindowManager() ?: return@runCatching false
            if (enabled) {
                val targetDpi = computeTargetTabletDpi(context)
                if (cachedSetDpiMethod == null) {
                    cachedSetDpiMethod = wms.javaClass.methods.firstOrNull { method ->
                        method.name == "setForcedDisplayDensityForUser" &&
                            method.parameterTypes.size == 3 &&
                            method.parameterTypes.all { it == intType }
                    }
                }
                val method = cachedSetDpiMethod ?: return@runCatching false
                method.invoke(wms, Display.DEFAULT_DISPLAY, targetDpi, -2)
                appliedTabletMode = true
                Logger.i(TAG, "Success", "Successfully called setForcedDisplayDensityForUser(DEFAULT_DISPLAY, $targetDpi, USER_CURRENT)")
                true
            } else {
                if (cachedClearDpiMethod == null) {
                    cachedClearDpiMethod = wms.javaClass.methods.firstOrNull { method ->
                        method.name == "clearForcedDisplayDensityForUser" &&
                            method.parameterTypes.size == 2 &&
                            method.parameterTypes.all { it == intType }
                    }
                }
                val method = cachedClearDpiMethod ?: return@runCatching false
                method.invoke(wms, Display.DEFAULT_DISPLAY, -2)
                appliedTabletMode = false
                Logger.i(TAG, "Success", "Successfully called clearForcedDisplayDensityForUser(DEFAULT_DISPLAY, USER_CURRENT)")
                true
            }
        }.onFailure { e ->
            Logger.w(TAG, "Fallback", "IWindowManager density update failed; falling back to Settings.Secure: ${e.message}")
        }.getOrDefault(false)

        if (iwmSucceeded) return

        runCatching {
            if (enabled) {
                val targetDpi = computeTargetTabletDpi(context)
                Settings.Secure.putInt(context.contentResolver, "display_density_forced", targetDpi)
                appliedTabletMode = true
                Logger.i(TAG, "Active", "Fallback: Set display_density_forced = $targetDpi")
            } else {
                Settings.Secure.putString(context.contentResolver, "display_density_forced", null)
                appliedTabletMode = false
                Logger.i(TAG, "Active", "Fallback: Cleared display_density_forced")
            }
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to update display density via Settings.Secure fallback", e)
        }
    }
}
