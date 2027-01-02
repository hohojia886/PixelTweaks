package io.github.hohojia886.pixeltweaks.app.presentation

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.app.SettingsRepository
import io.github.hohojia886.pixeltweaks.app.XposedServiceHolder
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ProcessHealthReport
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthSnapshot
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsViewModelTest {

    private lateinit var context: Context
    private lateinit var repository: SettingsRepository
    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setup() {
        SettingsRepository.resetForTest()
        XposedServiceHolder.resetForTest()

        context = ApplicationProvider.getApplicationContext()
        val deContext = context.createDeviceProtectedStorageContext()
        context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }

        repository = SettingsRepository.getInstance(context)
        viewModel = SettingsViewModel(repository)
    }

    @Test
    fun testInitialUiStateMatchesRepositoryDefaults() {
        val state = viewModel.uiState.value

        assertTrue(state.networkTraffic)
        assertFalse(state.tabletMode)
        assertFalse(state.enableBatteryInfo)
        assertTrue(state.unrestrictedScreenshots)
        assertFalse(state.allowDowngrade)
        assertFalse(state.bypassSignature)
        assertFalse(state.qqsBrightnessSlider)
        assertFalse(state.qsAutoBrightness)
        assertFalse(state.pinOngoingNotifications)
        assertFalse(state.lockscreenChargingDetails)
    }

    @Test
    fun testEventToggleBatteryInfoAndTabletModeUpdateState() {
        viewModel.onEvent(SettingsEvent.ToggleBatteryInfo(true))
        assertTrue(viewModel.uiState.value.enableBatteryInfo)
        viewModel.onEvent(SettingsEvent.ToggleBatteryInfo(false))
        assertFalse(viewModel.uiState.value.enableBatteryInfo)

        viewModel.onEvent(SettingsEvent.ToggleTabletMode(true))
        assertTrue(viewModel.uiState.value.tabletMode)

        viewModel.onEvent(SettingsEvent.ToggleQqsBrightnessSlider(true))
        assertTrue(viewModel.uiState.value.qqsBrightnessSlider)
        viewModel.onEvent(SettingsEvent.ToggleQqsBrightnessSlider(false))
        assertFalse(viewModel.uiState.value.qqsBrightnessSlider)

        viewModel.onEvent(SettingsEvent.ToggleQsAutoBrightness(true))
        assertTrue(viewModel.uiState.value.qsAutoBrightness)
        viewModel.onEvent(SettingsEvent.ToggleQsAutoBrightness(false))
        assertFalse(viewModel.uiState.value.qsAutoBrightness)

        viewModel.onEvent(SettingsEvent.TogglePinOngoingNotifications(true))
        assertTrue(viewModel.uiState.value.pinOngoingNotifications)
        viewModel.onEvent(SettingsEvent.TogglePinOngoingNotifications(false))
        assertFalse(viewModel.uiState.value.pinOngoingNotifications)

        viewModel.onEvent(SettingsEvent.ToggleLockscreenChargingDetails(true))
        assertTrue(viewModel.uiState.value.lockscreenChargingDetails)
        viewModel.onEvent(SettingsEvent.ToggleLockscreenChargingDetails(false))
        assertFalse(viewModel.uiState.value.lockscreenChargingDetails)
    }

    @Test
    fun testSecurityTimeoutTogglesPersistTimestampsAtomically() {
        viewModel.onEvent(SettingsEvent.ToggleAllowDowngrade(true))
        assertTrue(viewModel.uiState.value.allowDowngrade)
        assertTrue(repository.getDowngradeTimestamp() > 0L)
        viewModel.onEvent(SettingsEvent.ToggleAllowDowngrade(false))
        assertFalse(viewModel.uiState.value.allowDowngrade)
        assertEquals(0L, repository.getDowngradeTimestamp())

        viewModel.onEvent(SettingsEvent.ToggleBypassSignature(true))
        assertTrue(viewModel.uiState.value.bypassSignature)
        assertTrue(repository.getSignatureTimestamp() > 0L)
        viewModel.onEvent(SettingsEvent.ToggleBypassSignature(false))
        assertFalse(viewModel.uiState.value.bypassSignature)
        assertEquals(0L, repository.getSignatureTimestamp())
    }

    @Test
    fun testScreenOnOffAndStatusBarEventsUpdateStateCleanly() {
        viewModel.onEvent(SettingsEvent.ToggleBatteryInfo(true))
        viewModel.onEvent(SettingsEvent.OnScreenOff)
        viewModel.onEvent(SettingsEvent.OnScreenOn)
        assertTrue(viewModel.uiState.value.enableBatteryInfo)

        viewModel.onEvent(SettingsEvent.ToggleCameraEnergyRing(true))
        assertTrue(viewModel.uiState.value.cameraEnergyRing)
        viewModel.onEvent(SettingsEvent.ChangeRingRadiusOffset(1.2f))
        assertEquals(1.2f, viewModel.uiState.value.ringRadiusOffset)
        viewModel.onEvent(SettingsEvent.ChangeRingStrokeWidth(2.5f))
        assertEquals(2.5f, viewModel.uiState.value.ringStrokeWidth)
        viewModel.onEvent(SettingsEvent.ToggleRingOnlyCharging(true))
        assertTrue(viewModel.uiState.value.ringOnlyCharging)
        viewModel.onEvent(SettingsEvent.ToggleRingRotation(true))
        assertTrue(viewModel.uiState.value.ringRotation)

        viewModel.onEvent(SettingsEvent.ToggleStatusbarBatteryPercent(true))
        assertTrue(viewModel.uiState.value.statusbarBatteryPercent)
        viewModel.onEvent(SettingsEvent.ChangeTrafficInterval(3))
        assertEquals(3, viewModel.uiState.value.trafficInterval)
        viewModel.onEvent(SettingsEvent.ChangeTrafficFontSize(10f))
        assertEquals(10f, viewModel.uiState.value.trafficFontSize)
        viewModel.onEvent(SettingsEvent.ChangeTrafficThreshold(5))
        assertEquals(5, viewModel.uiState.value.trafficThreshold)
    }

    @Test
    fun testBackgroundScreenOnDoesNotStartBatteryPollingAndIdleSecuritySkipsTimer() {
        viewModel.onEvent(SettingsEvent.ToggleBatteryInfo(true))
        // Before OnResume (not foreground), OnScreenOn must not start polling.
        viewModel.onEvent(SettingsEvent.OnScreenOn)
        assertFalse(viewModel.isForeground)
        assertFalse(viewModel.isBatteryPollingRunningForTest)

        // Resuming with inactive security switches must NOT spawn securityTimerJob.
        viewModel.onEvent(SettingsEvent.OnResume)
        assertTrue(viewModel.isForeground)
        assertFalse(viewModel.isSecurityTimerRunningForTest)

        // Enabling allowDowngrade while foreground starts timer; disabling stops it.
        viewModel.onEvent(SettingsEvent.ToggleAllowDowngrade(true))
        assertTrue(viewModel.isSecurityTimerRunningForTest)
        viewModel.onEvent(SettingsEvent.ToggleAllowDowngrade(false))
        assertFalse(viewModel.isSecurityTimerRunningForTest)

        // Slider no-op with identical value leaves state untouched.
        val currentOffset = viewModel.uiState.value.ringRadiusOffset
        viewModel.onEvent(SettingsEvent.ChangeRingRadiusOffset(currentOffset))
        assertEquals(currentOffset, viewModel.uiState.value.ringRadiusOffset)

        viewModel.onEvent(SettingsEvent.OnPause)
        assertFalse(viewModel.isForeground)
        assertFalse(viewModel.isBatteryPollingRunningForTest)
    }

    @Test
    fun testHookHealthReportsIsolationAndRefreshBehavior() {
        val shadowApp = shadowOf(context as Application)
        shadowApp.clearBroadcastIntents()
        val initialUiState = viewModel.uiState.value

        viewModel.onEvent(SettingsEvent.OnResume)
        val resumeRequests = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_REQUEST_HEALTH_REPORT }
        assertEquals(IpcContract.TARGET_BROADCAST_PACKAGES.size, resumeRequests.size)

        val report = ProcessHealthReport(
            processName = IpcContract.SYSTEMUI_PACKAGE,
            reportedAtMillis = 1000L,
            snapshots = listOf(FeatureHealthSnapshot("QsBrightness", 5, 5L, true, "boom")),
        )
        viewModel.onEvent(SettingsEvent.ReceiveHealthReport(report))
        assertEquals(mapOf(IpcContract.SYSTEMUI_PACKAGE to report), viewModel.hookHealthReports.value)
        assertEquals(initialUiState, viewModel.uiState.value)

        shadowApp.clearBroadcastIntents()
        viewModel.onEvent(SettingsEvent.RequestHealthReports(clearExisting = false))
        assertEquals(1, viewModel.hookHealthReports.value.size)
        assertEquals(
            IpcContract.TARGET_BROADCAST_PACKAGES.size,
            shadowApp.broadcastIntents.count { it.action == IpcContract.ACTION_REQUEST_HEALTH_REPORT },
        )

        shadowApp.clearBroadcastIntents()
        viewModel.onEvent(SettingsEvent.RequestHealthReports(clearExisting = true))
        assertTrue(viewModel.hookHealthReports.value.isEmpty())
        assertEquals(
            IpcContract.TARGET_BROADCAST_PACKAGES.size,
            shadowApp.broadcastIntents.count { it.action == IpcContract.ACTION_REQUEST_HEALTH_REPORT },
        )
    }
}
