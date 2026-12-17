package io.github.hohojia886.pixeltweaks.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.hohojia886.pixeltweaks.R
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsEvent
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState
import kotlin.math.abs

/**
 * Status Bar section grouping visual status bar and camera cutout enhancements:
 * right-side battery percentage, camera cutout energy ring, real-time network traffic indicator,
 * and system VPN icon hiding.
 *
 * Isolating sliders here also keeps them decoupled from periodic 2-second Root battery telemetry recompositions.
 *
 * @param uiState Current immutable [SettingsUiState].
 * @param onEvent Intent callback dispatching changes to [io.github.hohojia886.pixeltweaks.app.presentation.SettingsViewModel].
 */
@Composable
internal fun StatusBarSection(
    uiState: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
) {
    val context = LocalContext.current

    CategoryHeader(stringResource(R.string.category_status_bar), Icons.Outlined.Tune)
    SettingsCard {
        SwitchSettingItem(
            title = stringResource(R.string.statusbar_battery_percent),
            summary = stringResource(R.string.statusbar_battery_percent_summary),
            checked = uiState.statusbarBatteryPercent,
            onCheckedChange = { onEvent(SettingsEvent.ToggleStatusbarBatteryPercent(it)) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        SwitchSettingItem(
            title = stringResource(R.string.camera_energy_ring),
            summary = stringResource(R.string.camera_energy_ring_summary),
            checked = uiState.cameraEnergyRing,
            onCheckedChange = { onEvent(SettingsEvent.ToggleCameraEnergyRing(it)) },
        )
        AnimatedVisibility(visible = uiState.cameraEnergyRing) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.ring_only_charging),
                    summary = stringResource(R.string.ring_only_charging_summary),
                    checked = uiState.ringOnlyCharging,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleRingOnlyCharging(it)) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SwitchSettingItem(
                    title = stringResource(R.string.enable_ring_rotation),
                    summary = stringResource(R.string.enable_ring_rotation_summary),
                    checked = uiState.ringRotation,
                    onCheckedChange = { onEvent(SettingsEvent.ToggleRingRotation(it)) },
                )
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    HorizontalDivider(
                        modifier = Modifier.padding(bottom = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )

                    val radiusValues = listOf(-2.0f, -1.0f, 0.0f, 1.0f, 2.0f)
                    val radiusIndex = radiusValues.minByOrNull { abs(it - uiState.ringRadiusOffset) }?.let { radiusValues.indexOf(it) } ?: 2
                    Text(
                        text = context.getString(R.string.ring_radius_offset_format, uiState.ringRadiusOffset),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Slider(
                        value = radiusIndex.toFloat(),
                        onValueChange = { onEvent(SettingsEvent.ChangeRingRadiusOffset(radiusValues[it.toInt().coerceIn(0, 4)])) },
                        valueRange = 0f..4f,
                        steps = 3,
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    val strokeValues = listOf(1.0f, 1.5f, 2.0f, 2.5f, 3.0f)
                    val strokeIndex = strokeValues.minByOrNull { abs(it - uiState.ringStrokeWidth) }?.let { strokeValues.indexOf(it) } ?: 2
                    Text(
                        text = context.getString(R.string.ring_stroke_width_format, uiState.ringStrokeWidth),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Slider(
                        value = strokeIndex.toFloat(),
                        onValueChange = { onEvent(SettingsEvent.ChangeRingStrokeWidth(strokeValues[it.toInt().coerceIn(0, 4)])) },
                        valueRange = 0f..4f,
                        steps = 3,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        SwitchSettingItem(
            title = stringResource(R.string.network_traffic),
            summary = stringResource(R.string.network_traffic_summary),
            checked = uiState.networkTraffic,
            onCheckedChange = { onEvent(SettingsEvent.ToggleNetworkTraffic(it)) },
        )
        AnimatedVisibility(visible = uiState.networkTraffic) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                HorizontalDivider(
                    modifier = Modifier.padding(bottom = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )

                val intervalValues = listOf(1, 2, 3, 4, 5)
                Text(
                    text = context.getString(R.string.traffic_interval_format, uiState.trafficInterval),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = intervalValues.indexOf(uiState.trafficInterval).coerceAtLeast(0).toFloat(),
                    onValueChange = { onEvent(SettingsEvent.ChangeTrafficInterval(intervalValues[it.toInt()])) },
                    valueRange = 0f..4f,
                    steps = 3,
                )

                Spacer(modifier = Modifier.height(8.dp))

                val fontValues = listOf(6f, 7f, 8f, 9f, 10f)
                Text(
                    text = context.getString(R.string.traffic_font_format, uiState.trafficFontSize.toInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = fontValues.indexOf(uiState.trafficFontSize).coerceAtLeast(0).toFloat(),
                    onValueChange = { onEvent(SettingsEvent.ChangeTrafficFontSize(fontValues[it.toInt()])) },
                    valueRange = 0f..4f,
                    steps = 3,
                )

                Spacer(modifier = Modifier.height(8.dp))

                val thresholdValues = listOf(0, 1, 10, 100, 1024)
                val thresholdText = when (uiState.trafficThreshold) {
                    0 -> stringResource(R.string.traffic_threshold_always)
                    1024 -> stringResource(R.string.traffic_threshold_mb)
                    else -> stringResource(R.string.traffic_threshold_kb, uiState.trafficThreshold)
                }
                Text(
                    text = thresholdText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = thresholdValues.indexOf(uiState.trafficThreshold).coerceAtLeast(0).toFloat(),
                    onValueChange = { onEvent(SettingsEvent.ChangeTrafficThreshold(thresholdValues[it.toInt()])) },
                    valueRange = 0f..4f,
                    steps = 3,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        SwitchSettingItem(
            title = stringResource(R.string.hide_vpn_icon),
            summary = stringResource(R.string.hide_vpn_icon_summary),
            checked = uiState.hideVpnIcon,
            onCheckedChange = { onEvent(SettingsEvent.ToggleHideVpnIcon(it)) },
        )
    }
}
