@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DEPRECATION")

package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.net.wifi.WifiManager
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Enhances Quick Settings tile behavior inside SystemUI on Android 17 CP3A/CP4A builds.
 *
 * Bypasses Android's "Pause Wi-Fi" behavior inside `WifiRepositoryImpl#pauseWifi` to force an
 * immediate `WifiManager.setWifiEnabled(false)` shutdown when toggled off.
 */
object QuickSettingsHook : FeatureHook {

    override val name = "QuickSettings"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "QuickSettings"

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isWifiFixEnabled = true
    @Volatile private var wifiManagerFieldCached: Field? = null

    /**
     * Installs Wi-Fi force-off interception on `WifiRepositoryImpl#pauseWifi`.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "QuickSettingsHook already installed in ${ctx.packageName}")
            return
        }
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Started", "Initializing QuickSettingsHook (wifiFix=$isWifiFixEnabled)")

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_QS_WIFI_FIX)) {
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Setting [enable_qs_wifi_fix] updated to $isWifiFixEnabled")
        }

        runCatching {
            val wifiRepoClass = ctx.classLoader.loadClass(
                "com.android.systemui.statusbar.pipeline.wifi.data.repository.prod.WifiRepositoryImpl"
            )
            val health = FeatureHealthGuard.handleFor(name)
            wifiRepoClass.declaredMethods.filter { it.name == "pauseWifi" }.forEach { method ->
                ctx.module.hookInterceptGuarded(method, health) { chain ->
                    if (!isWifiFixEnabled) {
                        Logger.i(TAG, "Running", "WiFi Fix disabled -> proceeding with factory pauseWifi")
                        return@hookInterceptGuarded HookProceed
                    }

                    val instance = chain.thisObject
                    val wifiManagerField = wifiManagerFieldCached ?: run {
                        val field = findField(instance.javaClass, "mWifiManager")
                            ?: findField(instance.javaClass, "wifiManager")
                        wifiManagerFieldCached = field
                        field
                    }

                    val wifiManager = wifiManagerField?.get(instance) as? WifiManager
                    if (wifiManager != null) {
                        Logger.i(TAG, "Success", "WiFi Fix active -> forcing setWifiEnabled(false)")
                        wifiManager.setWifiEnabled(false)
                        null
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "WifiRepositoryImpl class absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to hook WifiRepositoryImpl#pauseWifi", e)
            }
        }
    }

    /** Updates volatile state directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isWifiFixEnabled = settings.getBoolean(PreferenceKeys.ENABLE_QS_WIFI_FIX)
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isWifiFixEnabled = true
        wifiManagerFieldCached = null
    }
}
