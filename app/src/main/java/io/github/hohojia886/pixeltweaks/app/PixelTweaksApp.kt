package io.github.hohojia886.pixeltweaks.app

import android.app.Application
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Custom [Application] class for the PixelTweaks companion UI and background providers.
 *
 * Ensures [XposedServiceHolder] registers its framework listener strictly once at process startup
 * and wires [SettingsRepository] defensively before any Activity or BroadcastReceiver runs, including
 * during locked Direct Boot process starts.
 */
class PixelTweaksApp : Application() {

    override fun onCreate() {
        super.onCreate()
        XposedServiceHolder.initialize()
        runCatching {
            SettingsRepository.getInstance(this)
        }.onFailure { e ->
            Logger.e("App", "Error", "Failed initializing SettingsRepository on startup", e)
        }
    }
}
