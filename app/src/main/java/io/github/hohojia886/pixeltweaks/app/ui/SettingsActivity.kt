package io.github.hohojia886.pixeltweaks.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsEvent
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsViewModel
import io.github.hohojia886.pixeltweaks.app.ui.components.SettingsScreen
import io.github.hohojia886.pixeltweaks.app.ui.theme.PixelTweaksTheme
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Main Settings Activity hosting the Jetpack Compose user interface.
 *
 * Binds [SettingsViewModel] state to [SettingsScreen] and registers screen state receivers
 * to pause/resume background battery polling when the screen turns off/on.
 */
class SettingsActivity : AppCompatActivity() {

    private val viewModel: SettingsViewModel by viewModels {
        SettingsViewModel.factory(applicationContext)
    }

    private var healthReportReceiver: BroadcastReceiver? = null

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> viewModel.onEvent(SettingsEvent.OnScreenOff)
                Intent.ACTION_SCREEN_ON -> viewModel.onEvent(SettingsEvent.OnScreenOn)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        // System screen power broadcasts require RECEIVER_EXPORTED on Android 14+.
        registerReceiver(screenStateReceiver, filter, Context.RECEIVER_EXPORTED)
        healthReportReceiver = IpcContract.registerHealthReportReceiver(this) { report ->
            viewModel.onEvent(SettingsEvent.ReceiveHealthReport(report))
        }

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            PixelTweaksTheme {
                SettingsScreen(
                    uiState = uiState,
                    batteryDataFlow = viewModel.batteryData,
                    hookHealthReportsFlow = viewModel.hookHealthReports,
                    onEvent = viewModel::onEvent,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onEvent(SettingsEvent.OnResume)
    }

    override fun onPause() {
        super.onPause()
        viewModel.onEvent(SettingsEvent.OnPause)
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(screenStateReceiver) }.onFailure { e ->
            Logger.d("Hook", "Probe", "Screen state receiver already unregistered: ${e.message}")
        }
        healthReportReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }.onFailure { e ->
                Logger.d("Hook", "Probe", "Health report receiver already unregistered: ${e.message}")
            }
            healthReportReceiver = null
        }
    }
}
