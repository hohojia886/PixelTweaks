package io.github.hohojia886.pixeltweaks.app

import android.app.Application

/**
 * Custom [Application] class for the PixelTweaks companion UI and background providers.
 *
 * Ensures [XposedServiceHolder] registers its framework listener strictly once at process startup
 * and wires [SettingsRepository] before any Activity or BroadcastReceiver interacts with preferences.
 */
class PixelTweaksApp : Application() {

    override fun onCreate() {
        super.onCreate()
        XposedServiceHolder.initialize()
        SettingsRepository.getInstance(this)
    }
}
