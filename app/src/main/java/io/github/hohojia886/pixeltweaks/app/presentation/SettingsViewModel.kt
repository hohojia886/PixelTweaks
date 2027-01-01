package io.github.hohojia886.pixeltweaks.app.presentation

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.hohojia886.pixeltweaks.app.SettingsRepository
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.BatteryUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * ViewModel managing [SettingsUiState] via Unidirectional Data Flow (UDF).
 * Handles battery info auto-refresh coroutine polling and security bypass 3-minute countdown timers.
 *
 * @param repository Singleton [SettingsRepository] handling CE/DE/RemotePreferences storage and IPC dispatches.
 */
class SettingsViewModel(
    private val repository: SettingsRepository,
) : ViewModel() {

    private val timeoutMillis = 3 * 60 * 1000L
    private val batteryRefreshIntervalMs = 2000L

    private val _uiState = MutableStateFlow(repository.loadInitialState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var batteryJob: Job? = null
    private var securityTimerJob: Job? = null
    @Volatile internal var isForeground: Boolean = false
        private set

    internal val isSecurityTimerRunningForTest: Boolean
        get() = securityTimerJob?.isActive == true

    internal val isBatteryPollingRunningForTest: Boolean
        get() = batteryJob?.isActive == true

    init {
        val currentLocales = AppCompatDelegate.getApplicationLocales()
        val currentTag = if (!currentLocales.isEmpty) currentLocales.get(0)?.toLanguageTag() ?: "" else ""
        if (currentTag.isNotEmpty()) {
            _uiState.update { it.copy(currentLanguageTag = currentTag) }
        }
    }

    /**
     * Processes user actions and Activity lifecycle [SettingsEvent]s, persisting updates via [repository].
     *
     * @param event Triggered UI action or lifecycle signal.
     */
    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.ChangeLanguage -> {
                _uiState.update { it.copy(currentLanguageTag = event.languageTag) }
                repository.savePreference(PreferenceKeys.APP_LANGUAGE, event.languageTag)
                val localeList = if (event.languageTag.isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(event.languageTag)
                }
                AppCompatDelegate.setApplicationLocales(localeList)
            }

            is SettingsEvent.ToggleBatteryInfo -> {
                _uiState.update { it.copy(enableBatteryInfo = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_BATTERY_INFO, event.enabled)
                if (event.enabled && isForeground) startBatteryAutoRefresh() else stopBatteryAutoRefresh()
            }

            is SettingsEvent.ToggleCameraEnergyRing -> {
                _uiState.update { it.copy(cameraEnergyRing = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, event.enabled)
            }

            is SettingsEvent.ToggleRingOnlyCharging -> {
                _uiState.update { it.copy(ringOnlyCharging = event.enabled) }
                repository.savePreference(PreferenceKeys.RING_ONLY_CHARGING, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.RING_ONLY_CHARGING, event.enabled)
            }

            is SettingsEvent.ToggleRingRotation -> {
                _uiState.update { it.copy(ringRotation = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_RING_ROTATION, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_RING_ROTATION, event.enabled)
            }

            is SettingsEvent.ChangeRingRadiusOffset -> {
                if (_uiState.value.ringRadiusOffset == event.offset) return
                _uiState.update { it.copy(ringRadiusOffset = event.offset) }
                repository.savePreference(PreferenceKeys.RING_RADIUS_OFFSET, event.offset)
                repository.dispatchUpdateBroadcast(PreferenceKeys.RING_RADIUS_OFFSET, event.offset)
            }

            is SettingsEvent.ChangeRingStrokeWidth -> {
                if (_uiState.value.ringStrokeWidth == event.width) return
                _uiState.update { it.copy(ringStrokeWidth = event.width) }
                repository.savePreference(PreferenceKeys.RING_STROKE_WIDTH, event.width)
                repository.dispatchUpdateBroadcast(PreferenceKeys.RING_STROKE_WIDTH, event.width)
            }

            is SettingsEvent.RefreshBatteryInfo -> {
                viewModelScope.launch { fetchBatteryData() }
            }

            is SettingsEvent.ToggleUnrestrictedScreenshots -> {
                _uiState.update { it.copy(unrestrictedScreenshots = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, event.enabled)
            }

            is SettingsEvent.ToggleEasyUnlock -> {
                _uiState.update { it.copy(easyUnlock = event.enabled) }
                if (!event.enabled) {
                    _uiState.update { it.copy(easyUnlockReboot = false) }
                    repository.savePreferences(
                        mapOf(
                            PreferenceKeys.ENABLE_EASY_UNLOCK to false,
                            PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT to false,
                        )
                    )
                    repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_EASY_UNLOCK, false)
                    repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, false)
                } else {
                    repository.savePreference(PreferenceKeys.ENABLE_EASY_UNLOCK, true)
                    repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_EASY_UNLOCK, true)
                }
            }

            is SettingsEvent.ToggleEasyUnlockReboot -> {
                _uiState.update { it.copy(easyUnlockReboot = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, event.enabled)
            }

            is SettingsEvent.ToggleAllowDowngrade -> {
                _uiState.update {
                    it.copy(
                        allowDowngrade = event.enabled,
                        allowDowngradeTimer = if (event.enabled) it.allowDowngradeTimer else null,
                    )
                }
                val payload = linkedMapOf<String, Any>(PreferenceKeys.ALLOW_DOWNGRADE to event.enabled)
                payload[PreferenceKeys.DOWNGRADE_TIMESTAMP] = if (event.enabled) System.currentTimeMillis() else 0L
                repository.savePreferences(payload)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ALLOW_DOWNGRADE, event.enabled)
                syncSecurityTimersState()
            }

            is SettingsEvent.ToggleBypassSignature -> {
                _uiState.update {
                    it.copy(
                        bypassSignature = event.enabled,
                        bypassSignatureTimer = if (event.enabled) it.bypassSignatureTimer else null,
                    )
                }
                val payload = linkedMapOf<String, Any>(PreferenceKeys.BYPASS_SIGNATURE to event.enabled)
                payload[PreferenceKeys.SIGNATURE_TIMESTAMP] = if (event.enabled) System.currentTimeMillis() else 0L
                repository.savePreferences(payload)
                repository.dispatchUpdateBroadcast(PreferenceKeys.BYPASS_SIGNATURE, event.enabled)
                syncSecurityTimersState()
            }

            is SettingsEvent.ToggleClearAll -> {
                _uiState.update { it.copy(clearAll = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_CLEAR_ALL, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_CLEAR_ALL, event.enabled)
            }

            is SettingsEvent.ToggleTabletMode -> {
                Logger.i("Density", "Active", "Tablet mode toggle changed: enabled=${event.enabled}")
                _uiState.update { it.copy(tabletMode = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_TABLET_MODE, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_TABLET_MODE, event.enabled)
            }

            is SettingsEvent.ToggleNetworkTraffic -> {
                _uiState.update { it.copy(networkTraffic = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, event.enabled)
            }

            is SettingsEvent.ToggleStatusbarBatteryPercent -> {
                _uiState.update { it.copy(statusbarBatteryPercent = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, event.enabled)
            }

            is SettingsEvent.ToggleHideVpnIcon -> {
                _uiState.update { it.copy(hideVpnIcon = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_HIDE_VPN_ICON, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_HIDE_VPN_ICON, event.enabled)
            }

            is SettingsEvent.ChangeTrafficInterval -> {
                if (_uiState.value.trafficInterval == event.interval) return
                _uiState.update { it.copy(trafficInterval = event.interval) }
                repository.savePreference(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL, event.interval)
                repository.dispatchUpdateBroadcast(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL, event.interval)
            }

            is SettingsEvent.ChangeTrafficFontSize -> {
                if (_uiState.value.trafficFontSize == event.size) return
                _uiState.update { it.copy(trafficFontSize = event.size) }
                repository.savePreference(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE, event.size)
                repository.dispatchUpdateBroadcast(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE, event.size)
            }

            is SettingsEvent.ChangeTrafficThreshold -> {
                if (_uiState.value.trafficThreshold == event.threshold) return
                _uiState.update { it.copy(trafficThreshold = event.threshold) }
                repository.savePreference(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD, event.threshold)
                repository.dispatchUpdateBroadcast(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD, event.threshold)
            }

            is SettingsEvent.ToggleDtLauncher -> {
                _uiState.update { it.copy(dtLauncher = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_DT_LAUNCHER, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_DT_LAUNCHER, event.enabled)
            }

            is SettingsEvent.ToggleDtLockscreen -> {
                _uiState.update { it.copy(dtLockscreen = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_DT_LOCKSCREEN, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_DT_LOCKSCREEN, event.enabled)
            }

            is SettingsEvent.ToggleDtStatusbar -> {
                _uiState.update { it.copy(dtStatusbar = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_DT_STATUSBAR, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_DT_STATUSBAR, event.enabled)
            }

            is SettingsEvent.ToggleQsWifiFix -> {
                _uiState.update { it.copy(qsWifiFix = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_QS_WIFI_FIX, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_QS_WIFI_FIX, event.enabled)
            }

            is SettingsEvent.ToggleQqsBrightnessSlider -> {
                _uiState.update { it.copy(qqsBrightnessSlider = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER, event.enabled)
            }

            is SettingsEvent.ToggleQsAutoBrightness -> {
                _uiState.update { it.copy(qsAutoBrightness = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS, event.enabled)
            }

            is SettingsEvent.TogglePinOngoingNotifications -> {
                _uiState.update { it.copy(pinOngoingNotifications = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS, event.enabled)
            }

            is SettingsEvent.ToggleLockscreenChargingDetails -> {
                _uiState.update { it.copy(lockscreenChargingDetails = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS, event.enabled)
            }

            is SettingsEvent.ToggleMasterLog -> {
                _uiState.update { it.copy(masterLog = event.enabled) }
                repository.savePreference(PreferenceKeys.ENABLE_MASTER_LOG, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.ENABLE_MASTER_LOG, event.enabled)
            }

            is SettingsEvent.ToggleLogSecurity -> {
                _uiState.update { it.copy(logSecurity = event.enabled) }
                repository.savePreference(PreferenceKeys.LOG_SECURITY, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.LOG_SECURITY, event.enabled)
            }

            is SettingsEvent.ToggleLogInterface -> {
                _uiState.update { it.copy(logInterface = event.enabled) }
                repository.savePreference(PreferenceKeys.LOG_INTERFACE, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.LOG_INTERFACE, event.enabled)
            }

            is SettingsEvent.ToggleLogGestures -> {
                _uiState.update { it.copy(logGestures = event.enabled) }
                repository.savePreference(PreferenceKeys.LOG_GESTURES, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.LOG_GESTURES, event.enabled)
            }

            is SettingsEvent.ToggleLogQuickSettings -> {
                _uiState.update { it.copy(logQuickSettings = event.enabled) }
                repository.savePreference(PreferenceKeys.LOG_QUICK_SETTINGS, event.enabled)
                repository.dispatchUpdateBroadcast(PreferenceKeys.LOG_QUICK_SETTINGS, event.enabled)
            }

            is SettingsEvent.OnResume -> {
                isForeground = true
                startBatteryAutoRefresh()
                syncSecurityTimersState()
                repository.syncAllAsync()
            }

            is SettingsEvent.OnPause -> {
                isForeground = false
                stopBatteryAutoRefresh()
                stopSecurityTimers()
                repository.syncAllAsync()
            }

            is SettingsEvent.OnScreenOff -> {
                Logger.i("Battery", "Active", "Screen OFF -> Pausing battery auto-refresh")
                stopBatteryAutoRefresh()
                stopSecurityTimers()
            }

            is SettingsEvent.OnScreenOn -> {
                if (isForeground) {
                    Logger.i("Battery", "Active", "Screen ON -> Resuming battery auto-refresh")
                    startBatteryAutoRefresh()
                    syncSecurityTimersState()
                }
            }
        }
    }

    private fun startBatteryAutoRefresh() {
        if (!_uiState.value.enableBatteryInfo || !isForeground) return
        stopBatteryAutoRefresh()

        batteryJob = viewModelScope.launch {
            while (true) {
                fetchBatteryData()
                delay(batteryRefreshIntervalMs)
            }
        }
    }

    private fun stopBatteryAutoRefresh() {
        batteryJob?.cancel()
        batteryJob = null
    }

    private suspend fun fetchBatteryData() {
        val data = runInterruptible(Dispatchers.IO) {
            BatteryUtils.fetchBatteryInfoWithRoot()
        }
        _uiState.update {
            it.copy(
                batteryStatus = data.status,
                batteryVoltageMv = data.voltageMv,
                batteryCurrentMa = data.currentMa,
                batteryPowerWatts = data.powerWatts,
                batteryCurrentChargeMah = data.currentChargeMah,
                batteryMaxChargeVoltageMv = data.maxChargeVoltageMv,
                batteryMaxChargeCurrentMa = data.maxChargeCurrentMa,
                batteryCycles = data.cycles,
                batteryRated = data.ratedMah,
                batteryEstimated = data.estMah,
                batteryCalculatedHealth = data.calculatedHealthCap,
                batteryHealthCapIndex = data.healthCapIndex,
                batteryOverallHealth = data.overallHealth,
                batteryTemp = data.tempCelsius,
                batteryResistanceAvg = data.resAvgMilli,
                batteryResistanceNow = data.resNowMilli,
                batteryHealthImpIndex = data.healthImpIndex,
                batterySerialNumber = data.serialNumber,
                batteryFirstUsage = data.firstUsageDate,
                batteryAge = data.batteryAge,
                batteryAafvOffset = data.aafvMilli,
            )
        }
    }

    private fun syncSecurityTimersState() {
        val state = _uiState.value
        val needsTimer = isForeground && (state.allowDowngrade || state.bypassSignature)
        if (needsTimer) {
            if (securityTimerJob?.isActive != true) {
                startSecurityTimers()
            }
        } else {
            stopSecurityTimers()
        }
    }

    private fun startSecurityTimers() {
        stopSecurityTimers()
        securityTimerJob = viewModelScope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                val currentState = _uiState.value

                if (currentState.allowDowngrade) {
                    val dgTime = repository.getDowngradeTimestamp()
                    val remaining = timeoutMillis - (now - dgTime)
                    if (remaining <= 0) {
                        _uiState.update { it.copy(allowDowngrade = false, allowDowngradeTimer = null) }
                        repository.savePreference(PreferenceKeys.ALLOW_DOWNGRADE, false)
                        repository.dispatchUpdateBroadcast(PreferenceKeys.ALLOW_DOWNGRADE, false)
                    } else {
                        _uiState.update { it.copy(allowDowngradeTimer = "${remaining / 1000}s") }
                    }
                } else if (currentState.allowDowngradeTimer != null) {
                    _uiState.update { it.copy(allowDowngradeTimer = null) }
                }

                if (currentState.bypassSignature) {
                    val sigTime = repository.getSignatureTimestamp()
                    val remaining = timeoutMillis - (now - sigTime)
                    if (remaining <= 0) {
                        _uiState.update { it.copy(bypassSignature = false, bypassSignatureTimer = null) }
                        repository.savePreference(PreferenceKeys.BYPASS_SIGNATURE, false)
                        repository.dispatchUpdateBroadcast(PreferenceKeys.BYPASS_SIGNATURE, false)
                    } else {
                        _uiState.update { it.copy(bypassSignatureTimer = "${remaining / 1000}s") }
                    }
                } else if (currentState.bypassSignatureTimer != null) {
                    _uiState.update { it.copy(bypassSignatureTimer = null) }
                }

                val updated = _uiState.value
                if (!updated.allowDowngrade && !updated.bypassSignature) {
                    securityTimerJob = null
                    break
                }

                delay(1000)
            }
        }
    }

    private fun stopSecurityTimers() {
        securityTimerJob?.cancel()
        securityTimerJob = null
    }

    override fun onCleared() {
        super.onCleared()
        stopBatteryAutoRefresh()
        stopSecurityTimers()
    }

    companion object {
        /**
         * Creates a [ViewModelProvider.Factory] backed by the singleton [SettingsRepository].
         *
         * @param context Host [Context] used to resolve the singleton [SettingsRepository].
         * @return Configured [ViewModelProvider.Factory] instance.
         */
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(SettingsRepository.getInstance(context)) as T
                }
            }
    }
}
