package io.github.hohojia886.pixeltweaks.core.logging

import android.content.Intent
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoggerTest {

    @Before
    fun setUp() {
        Logger.resetForTest()
        ModuleSettings.resetForTest()
        Logger.isMasterEnabled = false
        Logger.logSecurity = true
        Logger.logInterface = true
        Logger.logGestures = true
        Logger.logQuickSettings = true
    }

    @Test
    fun testIsSubEnabledMapping() {
        assertTrue(Logger.isSubEnabled("Security"))
        assertTrue(Logger.isSubEnabled("EasyUnlock"))
        assertTrue(Logger.isSubEnabled("Screenshot"))
        assertTrue(Logger.isSubEnabled("HideVpn"))

        assertTrue(Logger.isSubEnabled("Interface"))
        assertTrue(Logger.isSubEnabled("ClearAll"))
        assertTrue(Logger.isSubEnabled("Traffic"))
        assertTrue(Logger.isSubEnabled("Battery"))
        assertTrue(Logger.isSubEnabled("EnergyRing"))

        assertTrue(Logger.isSubEnabled("DT2S"))
        assertTrue(Logger.isSubEnabled("QuickSettings"))

        assertTrue(Logger.isSubEnabled("Hook"))
        assertTrue(Logger.isSubEnabled("Runtime"))
        assertTrue(Logger.isSubEnabled("Settings"))
        assertTrue(Logger.isSubEnabled("Ipc"))

        Logger.logSecurity = false
        assertFalse(Logger.isSubEnabled("Security"))
        assertFalse(Logger.isSubEnabled("EasyUnlock"))
        assertFalse(Logger.isSubEnabled("Screenshot"))
        assertFalse(Logger.isSubEnabled("HideVpn"))

        Logger.logInterface = false
        assertFalse(Logger.isSubEnabled("Interface"))
        assertFalse(Logger.isSubEnabled("ClearAll"))
        assertFalse(Logger.isSubEnabled("Traffic"))
        assertFalse(Logger.isSubEnabled("Battery"))
        assertFalse(Logger.isSubEnabled("EnergyRing"))

        Logger.logGestures = false
        assertFalse(Logger.isSubEnabled("DT2S"))

        Logger.logQuickSettings = false
        assertFalse(Logger.isSubEnabled("QuickSettings"))
    }

    @Test
    fun testAttachToSettingsUpdatesLoggerFlagsReactively() {
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_MASTER_LOG, true)
        ModuleSettings.putForTest(PreferenceKeys.LOG_SECURITY, false)

        Logger.attachToSettings(ModuleSettings)
        assertTrue(Logger.isMasterEnabled)
        assertFalse(Logger.logSecurity)

        val updateIntent = Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
            putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.LOG_SECURITY)
            putExtra(PreferenceKeys.EXTRA_VALUE, true)
        }
        ModuleSettings.applyBroadcast(updateIntent)
        assertTrue(Logger.logSecurity)
    }

    @Test
    fun testHandleBroadcastSyncSettings() {
        val intent = Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
            putExtra(PreferenceKeys.ENABLE_MASTER_LOG, true)
            putExtra(PreferenceKeys.LOG_SECURITY, false)
            putExtra(PreferenceKeys.LOG_INTERFACE, false)
            putExtra(PreferenceKeys.LOG_GESTURES, false)
            putExtra(PreferenceKeys.LOG_QUICK_SETTINGS, false)
        }

        Logger.handleBroadcast(intent)

        assertTrue(Logger.isMasterEnabled)
        assertFalse(Logger.logSecurity)
        assertFalse(Logger.logInterface)
        assertFalse(Logger.logGestures)
        assertFalse(Logger.logQuickSettings)
    }

    @Test
    fun testMockLoggerCapturedMessagesAndAlwaysLogsHookRuntimeErrors() {
        var lastTag = ""
        var lastMsg = ""

        val testLogger = object : Logger.Logger {
            override fun v(tag: String, msg: String) { lastTag = tag; lastMsg = msg }
            override fun d(tag: String, msg: String) { lastTag = tag; lastMsg = msg }
            override fun i(tag: String, msg: String) { lastTag = tag; lastMsg = msg }
            override fun w(tag: String, msg: String) { lastTag = tag; lastMsg = msg }
            override fun e(tag: String, msg: String, tr: Throwable?) { lastTag = tag; lastMsg = msg }
        }

        Logger.logger = testLogger
        Logger.isMasterEnabled = false

        Logger.e("Runtime", "Error", "Anchor hook failed")
        assertEquals("PXTK_Runtime", lastTag)
        assertEquals("[Error] Anchor hook failed", lastMsg)

        Logger.e("Settings", "Sync", "DE reconciliation failed")
        assertEquals("PXTK_Settings", lastTag)
        assertEquals("[Sync] DE reconciliation failed", lastMsg)

        Logger.e("Ipc", "Broadcast", "Sender failed")
        assertEquals("PXTK_Ipc", lastTag)
        assertEquals("[Broadcast] Sender failed", lastMsg)

        Logger.e("SystemUiEventHub", "Error", "Receiver registration failed")
        assertEquals("PXTK_SystemUiEventHub", lastTag)
        assertEquals("[Error] Receiver registration failed", lastMsg)

        lastTag = ""
        Logger.i("Settings", "Sync", "Suppressed info when master off")
        assertEquals("", lastTag)

        Logger.isMasterEnabled = true
        Logger.i("Security", "Active", "Bypassed package check")
        assertEquals("PXTK_Security", lastTag)
        assertEquals("[Active] Bypassed package check", lastMsg)
    }

    @Test
    fun testLazyLambdaLoggingAvoidsEvaluationWhenDisabled() {
        var evaluations = 0
        var lastLogged = ""
        Logger.logger = object : Logger.Logger {
            override fun v(tag: String, msg: String) {}
            override fun d(tag: String, msg: String) { lastLogged = msg }
            override fun i(tag: String, msg: String) { lastLogged = msg }
            override fun w(tag: String, msg: String) { lastLogged = msg }
            override fun e(tag: String, msg: String, tr: Throwable?) {}
        }

        Logger.isMasterEnabled = false
        assertFalse(Logger.isLoggable("Security"))
        Logger.d("Security", "Probe") { evaluations++; "skipped-master-off" }
        assertEquals(0, evaluations)

        Logger.isMasterEnabled = true
        Logger.logSecurity = false
        assertFalse(Logger.isLoggable("Security"))
        Logger.w("Security", "Probe") { evaluations++; "skipped-sub-off" }
        assertEquals(0, evaluations)

        Logger.logSecurity = true
        assertTrue(Logger.isLoggable("Security"))
        Logger.d("Security", "Probe") { evaluations++; "evaluated" }
        assertEquals(1, evaluations)
        assertEquals("[Probe] evaluated", lastLogged)
    }
}
