package io.github.hohojia886.pixeltweaks.app.presentation

import io.github.hohojia886.pixeltweaks.core.ipc.ProcessHealthReport

/**
 * Sealed interface representing all user intents and system lifecycle events
 * handled by [SettingsViewModel].
 */
sealed interface SettingsEvent {
    data class ChangeLanguage(val languageTag: String) : SettingsEvent

    data class ToggleBatteryInfo(val enabled: Boolean) : SettingsEvent
    data class ToggleCameraEnergyRing(val enabled: Boolean) : SettingsEvent
    data class ToggleRingOnlyCharging(val enabled: Boolean) : SettingsEvent
    data class ToggleRingRotation(val enabled: Boolean) : SettingsEvent
    data class ChangeRingRadiusOffset(val offset: Float) : SettingsEvent
    data class ChangeRingStrokeWidth(val width: Float) : SettingsEvent

    data class ToggleUnrestrictedScreenshots(val enabled: Boolean) : SettingsEvent
    data class ToggleEasyUnlock(val enabled: Boolean) : SettingsEvent
    data class ToggleEasyUnlockReboot(val enabled: Boolean) : SettingsEvent
    data class ToggleAllowDowngrade(val enabled: Boolean) : SettingsEvent
    data class ToggleBypassSignature(val enabled: Boolean) : SettingsEvent

    data class ToggleClearAll(val enabled: Boolean) : SettingsEvent
    data class ToggleTabletMode(val enabled: Boolean) : SettingsEvent
    data class ToggleNetworkTraffic(val enabled: Boolean) : SettingsEvent
    data class ToggleStatusbarBatteryPercent(val enabled: Boolean) : SettingsEvent
    data class ToggleHideVpnIcon(val enabled: Boolean) : SettingsEvent
    data class ChangeTrafficInterval(val interval: Int) : SettingsEvent
    data class ChangeTrafficFontSize(val size: Float) : SettingsEvent
    data class ChangeTrafficThreshold(val threshold: Int) : SettingsEvent

    data class ToggleDtLauncher(val enabled: Boolean) : SettingsEvent
    data class ToggleDtLockscreen(val enabled: Boolean) : SettingsEvent
    data class ToggleDtStatusbar(val enabled: Boolean) : SettingsEvent

    data class ToggleQsWifiFix(val enabled: Boolean) : SettingsEvent
    data class ToggleQqsBrightnessSlider(val enabled: Boolean) : SettingsEvent
    data class ToggleQsAutoBrightness(val enabled: Boolean) : SettingsEvent
    data class TogglePinOngoingNotifications(val enabled: Boolean) : SettingsEvent
    data class ToggleLockscreenChargingDetails(val enabled: Boolean) : SettingsEvent

    data class ToggleMasterLog(val enabled: Boolean) : SettingsEvent
    data class ToggleLogSecurity(val enabled: Boolean) : SettingsEvent
    data class ToggleLogInterface(val enabled: Boolean) : SettingsEvent
    data class ToggleLogGestures(val enabled: Boolean) : SettingsEvent
    data class ToggleLogQuickSettings(val enabled: Boolean) : SettingsEvent

    data class RequestHealthReports(val clearExisting: Boolean = false) : SettingsEvent
    data class ReceiveHealthReport(val report: ProcessHealthReport) : SettingsEvent

    data object OnResume : SettingsEvent
    data object OnPause : SettingsEvent
    data object OnScreenOff : SettingsEvent
    data object OnScreenOn : SettingsEvent
}
