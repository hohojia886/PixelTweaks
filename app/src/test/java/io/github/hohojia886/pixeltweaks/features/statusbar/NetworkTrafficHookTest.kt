package io.github.hohojia886.pixeltweaks.features.statusbar

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkTrafficHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        NetworkTrafficHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testReactiveSettingsSyncUpdatesTrafficParameters() {
        val classLoader = mock(ClassLoader::class.java)
        NetworkTrafficHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false)
                putExtra(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL, 2)
                putExtra(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD, 5)
                putExtra(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE, 10f)
            }
        )

        assertFalse(NetworkTrafficHook.isEnabled)
        assertEquals(2000L, NetworkTrafficHook.updateInterval)
        assertEquals(5120L, NetworkTrafficHook.autoHideThreshold)
        assertEquals(10f, NetworkTrafficHook.fontSizeSp)
    }

    @Test
    fun testShouldPollRequiresAllActiveConditionsAndFormatsGigabyteSpeeds() {
        NetworkTrafficHook.isEnabled = true
        NetworkTrafficHook.isScreenOn = true
        NetworkTrafficHook.hasActiveNetwork = true
        NetworkTrafficHook.isPausedForKeyguard = false
        assertTrue(NetworkTrafficHook.shouldPoll())

        NetworkTrafficHook.hasActiveNetwork = false
        assertFalse(NetworkTrafficHook.shouldPoll())
        NetworkTrafficHook.hasActiveNetwork = true

        NetworkTrafficHook.isScreenOn = false
        assertFalse(NetworkTrafficHook.shouldPoll())
        NetworkTrafficHook.isScreenOn = true

        NetworkTrafficHook.isPausedForKeyguard = true
        assertFalse(NetworkTrafficHook.shouldPoll())
        NetworkTrafficHook.isPausedForKeyguard = false

        assertEquals("512 B", NetworkTrafficHook.formatSpeedForTest(512L))
        assertEquals("1.5K", NetworkTrafficHook.formatSpeedForTest(1_500L))
        assertEquals("12M", NetworkTrafficHook.formatSpeedForTest(12_000_000L))
        assertEquals("1.5G", NetworkTrafficHook.formatSpeedForTest(1_500_000_000L))
        assertEquals("12G", NetworkTrafficHook.formatSpeedForTest(12_000_000_000L))
    }

    @Test
    fun testEvaluatePollingStateSelfHealsStaleKeyguardPauseWhenUnlocked() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        ProcessRuntime.notifyContextAvailable(context)

        NetworkTrafficHook.isEnabled = true
        NetworkTrafficHook.isScreenOn = true
        NetworkTrafficHook.hasActiveNetwork = true
        NetworkTrafficHook.isPausedForKeyguard = true

        NetworkTrafficHook.evaluatePollingState()

        assertFalse(NetworkTrafficHook.isPausedForKeyguard)
        assertTrue(NetworkTrafficHook.shouldPoll())
    }

    @Test
    fun testComputeBytesPerSecondRejectsZeroOrNegativeDeltaTime() {
        kotlin.test.assertNull(NetworkTrafficHook.computeBytesPerSecond(1024L, 0L))
        kotlin.test.assertNull(NetworkTrafficHook.computeBytesPerSecond(1024L, -10L))
        kotlin.test.assertNull(NetworkTrafficHook.computeBytesPerSecond(-5L, 1000L))
        assertEquals(2048L, NetworkTrafficHook.computeBytesPerSecond(2048L, 1000L))
        assertEquals(4000L, NetworkTrafficHook.computeBytesPerSecond(2000L, 500L))
    }

    @Test
    fun testThresholdChangeImmediatelyUpdatesVisibilityAtSteadyTraffic() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val classLoader = mock(ClassLoader::class.java)
        NetworkTrafficHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        NetworkTrafficHook.isEnabled = true
        NetworkTrafficHook.isScreenOn = true
        NetworkTrafficHook.hasActiveNetwork = true
        NetworkTrafficHook.isPausedForKeyguard = false
        NetworkTrafficHook.autoHideThreshold = 1024L

        val trafficView = NetworkTrafficHook.attachTrafficViewForTest(context)
        NetworkTrafficHook.setMeasuredSpeedsForTest(rx = 2048L, tx = 2048L)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD)
                putExtra(PreferenceKeys.EXTRA_VALUE, 5)
            }
        )
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        assertEquals(android.view.View.GONE, trafficView.visibility)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD)
                putExtra(PreferenceKeys.EXTRA_VALUE, 1)
            }
        )
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        assertEquals(android.view.View.VISIBLE, trafficView.visibility)
    }
}
