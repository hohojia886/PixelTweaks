package io.github.hohojia886.pixeltweaks.app.ui.components

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import io.github.hohojia886.pixeltweaks.R
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsEvent
import io.github.hohojia886.pixeltweaks.core.ui.BatteryData
import kotlinx.coroutines.flow.StateFlow

/**
 * Battery Info diagnostics section displaying Root hardware battery metrics.
 *
 * Collects [batteryDataFlow] strictly inside [BatteryDiagnosticsMetrics] so periodic 2-second
 * polling never triggers recomposition of [SettingsScreen] or unrelated settings cards.
 *
 * @param enableBatteryInfo Whether live battery diagnostics polling is enabled.
 * @param batteryDataFlow Isolated [StateFlow] carrying live hardware [BatteryData] readings.
 * @param onEvent Event callback dispatching toggle changes.
 */
@Composable
internal fun BatteryDiagnosticsSection(
    enableBatteryInfo: Boolean,
    batteryDataFlow: StateFlow<BatteryData>,
    onEvent: (SettingsEvent) -> Unit,
) {
    CategoryHeader(stringResource(R.string.category_battery), AppIcons.BatteryChargingFull)
    SettingsCard {
        SwitchSettingItem(
            title = stringResource(R.string.enable_battery_info),
            summary = stringResource(R.string.enable_battery_info_summary),
            checked = enableBatteryInfo,
            onCheckedChange = { onEvent(SettingsEvent.ToggleBatteryInfo(it)) },
        )

        if (enableBatteryInfo) {
            BatteryDiagnosticsMetrics(batteryDataFlow)
        }
    }
}

@Composable
private fun BatteryDiagnosticsMetrics(batteryDataFlow: StateFlow<BatteryData>) {
    val data by batteryDataFlow.collectAsState()

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    BatteryMetricItem(stringResource(R.string.battery_status), data.status)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val powerStr = stringResource(R.string.battery_power_format, data.powerWatts, data.currentMa)
    BatteryMetricItem(stringResource(R.string.battery_power_current), powerStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val voltStr = if (data.voltageMv > 0) stringResource(R.string.battery_voltage_format, data.voltageMv / 1000.0f, data.voltageMv) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_voltage), voltStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val chargeStr = if (data.currentChargeMah > 0) stringResource(R.string.battery_capacity_format, data.currentChargeMah) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_current_stored), chargeStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val limitsStr = if (data.maxChargeVoltageMv > 0 && data.maxChargeCurrentMa > 0) {
        stringResource(R.string.battery_max_limits_format, data.maxChargeVoltageMv, data.maxChargeCurrentMa)
    } else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_max_limits), limitsStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val cyclesStr = if (data.cycles >= 0) stringResource(R.string.battery_cycles_format, data.cycles) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_cycles), cyclesStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val ratedStr = if (data.ratedMah > 0) stringResource(R.string.battery_capacity_format, data.ratedMah) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_rated_capacity), ratedStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val estStr = if (data.estMah > 0) stringResource(R.string.battery_capacity_format, data.estMah) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_estimated_capacity), estStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val calcHealthStr = if (data.calculatedHealthCap > 0) stringResource(R.string.battery_health_format, data.calculatedHealthCap) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_calculated_health), calcHealthStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val healthCapStr = if (data.healthCapIndex > 0) stringResource(R.string.battery_health_format, data.healthCapIndex) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_health_capacity_index), healthCapStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    BatteryMetricItem(stringResource(R.string.battery_overall_health), data.overallHealth)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val tempStr = if (!data.tempCelsius.isNaN()) stringResource(R.string.battery_temp_format, data.tempCelsius) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_temperature), tempStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val resAvgStr = if (data.resAvgMilli > 0) stringResource(R.string.battery_milli_format, data.resAvgMilli) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_resistance_avg), resAvgStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val resNowStr = if (data.resNowMilli > 0) stringResource(R.string.battery_milli_format, data.resNowMilli) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_resistance_now), resNowStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val healthImpStr = if (data.healthImpIndex > 0) stringResource(R.string.battery_health_format, data.healthImpIndex) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_health_impedance_index), healthImpStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    BatteryMetricItem(stringResource(R.string.battery_serial_number), data.serialNumber)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val ageStr = if (data.firstUsageDate != "N/A") stringResource(R.string.battery_first_usage_age_format, data.firstUsageDate, data.batteryAge) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_first_usage), ageStr)

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    val aafvStr = if (data.aafvMilli >= 0) stringResource(R.string.battery_aafv_format, data.aafvMilli) else stringResource(R.string.battery_unknown)
    BatteryMetricItem(stringResource(R.string.battery_aafv_offset), aafvStr)
}
