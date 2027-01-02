package io.github.hohojia886.pixeltweaks.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.hohojia886.pixeltweaks.BuildConfig
import io.github.hohojia886.pixeltweaks.R
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsEvent
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState
import io.github.hohojia886.pixeltweaks.core.ipc.ProcessHealthReport
import io.github.hohojia886.pixeltweaks.core.ui.BatteryData
import io.github.hohojia886.pixeltweaks.core.ui.DensityUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Main Jetpack Compose screen rendering the reorganized v1.4.0 PixelTweaks Settings UI.
 *
 * Groups settings cleanly across Status Bar, Interface & Quick Settings, Gestures & Interactions,
 * System & Security, Battery Info, Debug Logging (Debug builds), and Others.
 *
 * @param uiState Current immutable [SettingsUiState] state instance.
 * @param batteryDataFlow Isolated hardware battery telemetry stream collected only inside diagnostics.
 * @param onEvent Event callback dispatching intents to [io.github.hohojia886.pixeltweaks.app.presentation.SettingsViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    batteryDataFlow: StateFlow<BatteryData> = remember { MutableStateFlow(BatteryData()) },
    hookHealthReportsFlow: StateFlow<Map<String, ProcessHealthReport>> = remember { MutableStateFlow(emptyMap()) },
    onEvent: (SettingsEvent) -> Unit,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // 1. Status Bar & Camera Cutout
            StatusBarSection(uiState = uiState, onEvent = onEvent)

            Spacer(modifier = Modifier.height(20.dp))

            // 2. Interface & Quick Settings
            CategoryHeader(stringResource(R.string.category_interface), Icons.Outlined.Settings)
            SettingsCard {
                SwitchSettingItem(
                    title = stringResource(R.string.clear_all_button),
                    summary = stringResource(R.string.clear_all_button_summary),
                    checked = uiState.clearAll,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleClearAll(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.qs_wifi_fix),
                    summary = stringResource(R.string.qs_wifi_fix_summary),
                    checked = uiState.qsWifiFix,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleQsWifiFix(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.qs_brightness_in_qqs),
                    summary = stringResource(R.string.qs_brightness_in_qqs_summary),
                    checked = uiState.qqsBrightnessSlider,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleQqsBrightnessSlider(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.qs_auto_brightness),
                    summary = stringResource(R.string.qs_auto_brightness_summary),
                    checked = uiState.qsAutoBrightness,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleQsAutoBrightness(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.pin_ongoing_notifications),
                    summary = stringResource(R.string.pin_ongoing_notifications_summary),
                    checked = uiState.pinOngoingNotifications,
                    onCheckedChange = { onEvent(SettingsEvent.TogglePinOngoingNotifications(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.lockscreen_charging_details),
                    summary = stringResource(R.string.lockscreen_charging_details_summary),
                    checked = uiState.lockscreenChargingDetails,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleLockscreenChargingDetails(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                val targetDpi = remember(context) {
                    val minPx = DensityUtils.getRealMinPx(context)
                    DensityUtils.calculateTabletDpi(minPx)
                }
                val tabletSummary = if (uiState.tabletMode) {
                    stringResource(R.string.tablet_mode_active_summary, targetDpi)
                } else {
                    stringResource(R.string.tablet_mode_summary, targetDpi)
                }
                SwitchSettingItem(
                    title = stringResource(R.string.tablet_mode),
                    summary = tabletSummary,
                    checked = uiState.tabletMode,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleTabletMode(it)) },
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 3. Gestures & Interactions
            CategoryHeader(stringResource(R.string.category_interaction), AppIcons.Gesture)
            SettingsCard {
                SwitchSettingItem(
                    title = stringResource(R.string.dt_launcher),
                    summary = stringResource(R.string.dt_launcher_summary),
                    checked = uiState.dtLauncher,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleDtLauncher(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.dt_lockscreen),
                    summary = stringResource(R.string.dt_lockscreen_summary),
                    checked = uiState.dtLockscreen,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleDtLockscreen(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.dt_statusbar),
                    summary = stringResource(R.string.dt_statusbar_summary),
                    checked = uiState.dtStatusbar,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleDtStatusbar(it)) },
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 4. System & Security
            CategoryHeader(stringResource(R.string.category_security), AppIcons.Security)
            SettingsCard {
                SwitchSettingItem(
                    title = stringResource(R.string.unrestricted_screenshots),
                    summary = stringResource(R.string.unrestricted_screenshots_summary),
                    checked = uiState.unrestrictedScreenshots,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleUnrestrictedScreenshots(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.easy_unlock),
                    summary = stringResource(R.string.easy_unlock_summary),
                    checked = uiState.easyUnlock,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleEasyUnlock(it)) },
                )
                AnimatedVisibility(visible = uiState.easyUnlock) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        SwitchSettingItem(
                            title = stringResource(R.string.easy_unlock_reboot),
                            summary = stringResource(R.string.easy_unlock_reboot_summary),
                            checked = uiState.easyUnlockReboot,
                            onCheckedChange = { onEvent(SettingsEvent.ToggleEasyUnlockReboot(it)) },
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = if (uiState.allowDowngradeTimer != null) "${stringResource(R.string.allow_downgrade)} (${uiState.allowDowngradeTimer})" else stringResource(R.string.allow_downgrade),
                    summary = stringResource(R.string.allow_downgrade_summary),
                    checked = uiState.allowDowngrade,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleAllowDowngrade(it)) },
                    isWarning = uiState.allowDowngradeTimer != null,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = if (uiState.bypassSignatureTimer != null) "${stringResource(R.string.bypass_signature)} (${uiState.bypassSignatureTimer})" else stringResource(R.string.bypass_signature),
                    summary = stringResource(R.string.bypass_signature_summary),
                    checked = uiState.bypassSignature,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleBypassSignature(it)) },
                    isWarning = uiState.bypassSignatureTimer != null,
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 5. Battery Info (Root Hardware Diagnostics)
            BatteryDiagnosticsSection(
                enableBatteryInfo = uiState.enableBatteryInfo,
                batteryDataFlow = batteryDataFlow,
                onEvent = onEvent,
            )

            // 6. Debug Logging (Debug builds only)
            if (BuildConfig.DEBUG) {
                Spacer(modifier = Modifier.height(20.dp))
                CategoryHeader(stringResource(R.string.category_debug), AppIcons.BugReport)
                SettingsCard {
                    SwitchSettingItem(
                        title = stringResource(R.string.master_log),
                        summary = stringResource(R.string.master_log_summary),
                        checked = uiState.masterLog,
                        onCheckedChange = { onEvent(SettingsEvent.ToggleMasterLog(it)) },
                    )
                    AnimatedVisibility(visible = uiState.masterLog) {
                        Column {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            SwitchSettingItem(
                                title = stringResource(R.string.log_security),
                                summary = stringResource(R.string.log_security_summary),
                                checked = uiState.logSecurity,
                                onCheckedChange = { onEvent(SettingsEvent.ToggleLogSecurity(it)) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            SwitchSettingItem(
                                title = stringResource(R.string.log_interface),
                                summary = stringResource(R.string.log_interface_summary),
                                checked = uiState.logInterface,
                                onCheckedChange = { onEvent(SettingsEvent.ToggleLogInterface(it)) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            SwitchSettingItem(
                                title = stringResource(R.string.log_gestures),
                                summary = stringResource(R.string.log_gestures_summary),
                                checked = uiState.logGestures,
                                onCheckedChange = { onEvent(SettingsEvent.ToggleLogGestures(it)) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            SwitchSettingItem(
                                title = stringResource(R.string.log_quick_settings),
                                summary = stringResource(R.string.log_quick_settings_summary),
                                checked = uiState.logQuickSettings,
                                onCheckedChange = { onEvent(SettingsEvent.ToggleLogQuickSettings(it)) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 7. Others
            CategoryHeader(stringResource(R.string.category_others), AppIcons.MoreHoriz)
            OthersCard(
                currentLanguageTag = uiState.currentLanguageTag,
                onLanguageSelected = { tag -> onEvent(SettingsEvent.ChangeLanguage(tag)) },
                hookHealthReportsFlow = hookHealthReportsFlow,
                onRefreshHookHealth = { clear -> onEvent(SettingsEvent.RequestHealthReports(clearExisting = clear)) },
            )

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}
