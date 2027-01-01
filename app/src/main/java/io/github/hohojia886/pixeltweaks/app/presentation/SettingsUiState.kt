package io.github.hohojia886.pixeltweaks.app.presentation

/**
 * Single source of truth immutable UI state for the PixelTweaks Settings screen.
 * Holds feature toggles, live Root battery telemetry, and timing displays.
 */
data class SettingsUiState(
    /** App display language tag configuration state (empty = system default). */
    val currentLanguageTag: String = "",

    /** Security bypass configuration state properties. */
    val unrestrictedScreenshots: Boolean = true,
    val easyUnlock: Boolean = true,
    val easyUnlockReboot: Boolean = false,
    val allowDowngrade: Boolean = false,
    val allowDowngradeTimer: String? = null,
    val bypassSignature: Boolean = false,
    val bypassSignatureTimer: String? = null,

    /** Camera Energy Ring and Root battery diagnostics toggle properties. */
    val enableBatteryInfo: Boolean = false,
    val cameraEnergyRing: Boolean = false,
    val ringOnlyCharging: Boolean = false,
    val ringRotation: Boolean = false,
    val ringRadiusOffset: Float = 0f,
    val ringStrokeWidth: Float = 2.0f,

    /** Status bar, interface, and Quick Settings customization state properties. */
    val clearAll: Boolean = true,
    val tabletMode: Boolean = false,
    val networkTraffic: Boolean = true,
    val statusbarBatteryPercent: Boolean = false,
    val hideVpnIcon: Boolean = false,
    val trafficInterval: Int = 1,
    val trafficFontSize: Float = 8f,
    val trafficThreshold: Int = 1,
    val qsWifiFix: Boolean = true,
    val qqsBrightnessSlider: Boolean = false,
    val qsAutoBrightness: Boolean = false,
    val pinOngoingNotifications: Boolean = false,
    val lockscreenChargingDetails: Boolean = false,

    /** Double-tap gesture configuration state properties. */
    val dtLauncher: Boolean = true,
    val dtLockscreen: Boolean = true,
    val dtStatusbar: Boolean = true,

    /** Debug logging category configuration state properties. */
    val masterLog: Boolean = false,
    val logSecurity: Boolean = true,
    val logInterface: Boolean = true,
    val logGestures: Boolean = true,
    val logQuickSettings: Boolean = true,
)
