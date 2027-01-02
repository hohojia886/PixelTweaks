package io.github.hohojia886.pixeltweaks.core.ipc

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthSnapshot
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BroadcastSenderTest {

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        prefs = context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit(commit = true) {
            clear()
            putBoolean(PreferenceKeys.ENABLE_CLEAR_ALL, true)
            putBoolean(PreferenceKeys.ENABLE_TABLET_MODE, false)
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
        }
    }

    @Test
    fun testSyncAllSettingsTargetsEachScopeOnceAndIsolatesPasswordLengthToSystemUi() {
        BroadcastSender.syncAllSettings(context, prefs)

        val shadowApp = shadowOf(context as Application)
        val syncIntents = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_SETTINGS_SYNC }

        assertEquals(IpcContract.TARGET_BROADCAST_PACKAGES.size, syncIntents.size)
        assertEquals(IpcContract.TARGET_BROADCAST_PACKAGES, syncIntents.mapNotNull { it.`package` }.toSet())
        syncIntents.forEach { intent ->
            assertTrue((intent.flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0)
        }

        val sysUiIntent = syncIntents.first { it.`package` == IpcContract.SYSTEMUI_PACKAGE }
        assertTrue(sysUiIntent.hasExtra(PreferenceKeys.ENABLE_CLEAR_ALL))
        assertTrue(sysUiIntent.hasExtra(PreferenceKeys.ENABLE_TABLET_MODE))
        assertEquals(6, sysUiIntent.getIntExtra(PreferenceKeys.EXPECTED_PASS_LEN, -1))

        val launcherIntents = syncIntents.filter { it.`package` != IpcContract.SYSTEMUI_PACKAGE }
        launcherIntents.forEach { intent ->
            assertFalse(intent.hasExtra(PreferenceKeys.EXPECTED_PASS_LEN))
        }
    }

    @Test
    fun testSendUpdateBroadcastScopesExpectedPassLenToSystemUi() {
        BroadcastSender.sendUpdateBroadcast(context, PreferenceKeys.EXPECTED_PASS_LEN, 6, revision = 12L)

        val shadowApp = shadowOf(context as Application)
        val recent = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_SETTING_CHANGED }
        assertEquals(1, recent.size)
        assertEquals(IpcContract.SYSTEMUI_PACKAGE, recent.first().`package`)
        assertEquals(12L, recent.first().getLongExtra(PreferenceKeys.PREFS_REVISION, -1L))
        assertTrue((recent.first().flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0)
    }

    @Test
    fun testSendUpdateBroadcastTargetsAllScopePackagesForGeneralSettings() {
        BroadcastSender.sendUpdateBroadcast(context, PreferenceKeys.ENABLE_EASY_UNLOCK, true)

        val shadowApp = shadowOf(context as Application)
        val recent = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_SETTING_CHANGED }
        assertEquals(IpcContract.TARGET_BROADCAST_PACKAGES, recent.mapNotNull { it.`package` }.toSet())
        recent.forEach { intent ->
            assertEquals(PreferenceKeys.ENABLE_EASY_UNLOCK, intent.getStringExtra(PreferenceKeys.EXTRA_KEY))
            assertTrue(intent.getBooleanExtra(PreferenceKeys.EXTRA_VALUE, false))
            assertTrue((intent.flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0)
        }
    }

    @Test
    fun testRequestHealthReportsTargetsAllScopePackagesWithForegroundFlag() {
        BroadcastSender.requestHealthReports(context)

        val shadowApp = shadowOf(context as Application)
        val reqIntents = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_REQUEST_HEALTH_REPORT }
        assertEquals(IpcContract.TARGET_BROADCAST_PACKAGES, reqIntents.mapNotNull { it.`package` }.toSet())
        reqIntents.forEach { intent ->
            assertTrue((intent.flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0)
        }
    }

    @Test
    fun testSendHealthReportTargetsModulePackageWithDecodablePayload() {
        val snapshots = listOf(
            FeatureHealthSnapshot("QsBrightness", 5, 6L, true, "NoSuchMethodError: missing"),
        )
        BroadcastSender.sendHealthReport(
            context = context,
            processName = IpcContract.SYSTEMUI_PACKAGE,
            snapshots = snapshots,
            reportedAtMillis = 4242L,
        )

        val shadowApp = shadowOf(context as Application)
        val reportIntents = shadowApp.broadcastIntents.filter { it.action == IpcContract.ACTION_HEALTH_REPORT }
        assertEquals(1, reportIntents.size)
        val intent = reportIntents.first()
        assertEquals(IpcContract.PACKAGE_NAME, intent.`package`)
        assertTrue((intent.flags and Intent.FLAG_RECEIVER_FOREGROUND) != 0)

        val decoded = HookHealthReport.readFromIntent(intent)
        assertNotNull(decoded)
        assertEquals(IpcContract.SYSTEMUI_PACKAGE, decoded.processName)
        assertEquals(4242L, decoded.reportedAtMillis)
        assertEquals(snapshots, decoded.snapshots)
    }
}
