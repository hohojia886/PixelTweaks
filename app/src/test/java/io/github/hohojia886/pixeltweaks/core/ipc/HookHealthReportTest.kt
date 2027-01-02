package io.github.hohojia886.pixeltweaks.core.ipc

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthSnapshot
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HookHealthReportTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        IpcContract.resetForTest()
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        IpcContract.resetForTest()
    }

    private fun installPackage(pkg: String, uid: Int, flags: Int) {
        val pm = shadowOf(context.packageManager)
        pm.setPackagesForUid(uid, pkg)
        pm.installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    this.uid = uid
                    this.flags = flags
                }
            }
        )
    }

    @Test
    fun testRoundTripSerializationAndCounts() {
        val snapshots = listOf(
            FeatureHealthSnapshot("Alpha", 0, 0L, false, null),
            FeatureHealthSnapshot("Beta", 5, 7L, true, "IllegalStateException: boom"),
        )
        val intent = HookHealthReport.writeToIntent(
            intent = Intent(IpcContract.ACTION_HEALTH_REPORT),
            processName = IpcContract.SYSTEMUI_PACKAGE,
            snapshots = snapshots,
            reportedAtMillis = 123456L,
        )

        val decoded = HookHealthReport.readFromIntent(intent)
        assertNotNull(decoded)
        assertEquals(IpcContract.SYSTEMUI_PACKAGE, decoded.processName)
        assertEquals(123456L, decoded.reportedAtMillis)
        assertEquals(2, decoded.snapshots.size)
        assertEquals(1, decoded.trippedCount)
        assertEquals(1, decoded.healthyCount)
        assertEquals(snapshots[0], decoded.snapshots[0])
        assertEquals(snapshots[1], decoded.snapshots[1])
    }

    @Test
    fun testEmptyMalformedMismatchedAndOverCapPayloads() {
        assertNull(HookHealthReport.readFromIntent(Intent(IpcContract.ACTION_HEALTH_REPORT)))

        val emptyIntent = HookHealthReport.writeToIntent(
            intent = Intent(IpcContract.ACTION_HEALTH_REPORT),
            processName = "android",
            snapshots = emptyList(),
            reportedAtMillis = 10L,
        )
        val emptyReport = HookHealthReport.readFromIntent(emptyIntent)
        assertNotNull(emptyReport)
        assertTrue(emptyReport.snapshots.isEmpty())

        val mismatchedIntent = Intent(IpcContract.ACTION_HEALTH_REPORT).apply {
            putExtra(HookHealthReport.EXTRA_PROCESS_NAME, "android")
            putStringArrayListExtra(HookHealthReport.EXTRA_NAMES, arrayListOf("A", "B", "C"))
            putExtra(HookHealthReport.EXTRA_CONSECUTIVE, intArrayOf(1, -2))
            putExtra(HookHealthReport.EXTRA_TOTAL, longArrayOf(3L, 4L, 5L))
            putExtra(HookHealthReport.EXTRA_OPEN, booleanArrayOf(false, true))
            putStringArrayListExtra(HookHealthReport.EXTRA_ERRORS, arrayListOf("x\ny"))
        }
        val clamped = HookHealthReport.readFromIntent(mismatchedIntent)
        assertNotNull(clamped)
        assertEquals(2, clamped.snapshots.size)
        assertEquals("x y", clamped.snapshots[0].lastError)
        assertEquals(0, clamped.snapshots[1].consecutiveFailures)
        assertNull(clamped.snapshots[1].lastError)

        val oversized = (1..(HookHealthReport.MAX_SNAPSHOTS + 10)).map { idx ->
            FeatureHealthSnapshot("Feature$idx", 0, 0L, false, "e".repeat(220))
        }
        val cappedIntent = HookHealthReport.writeToIntent(
            intent = Intent(IpcContract.ACTION_HEALTH_REPORT),
            processName = IpcContract.SYSTEMUI_PACKAGE,
            snapshots = oversized,
        )
        val capped = HookHealthReport.readFromIntent(cappedIntent)
        assertNotNull(capped)
        assertEquals(HookHealthReport.MAX_SNAPSHOTS, capped.snapshots.size)
        assertEquals(HookHealthReport.MAX_ERROR_LENGTH, capped.snapshots.first().lastError?.length)
    }

    @Test
    fun testHealthReportReceiverEnforcesSenderTrust() {
        val sysUiUid = Process.myUid() + 200
        val launcherUid = Process.myUid() + 201
        val fakeLauncherUid = Process.myUid() + 202
        val untrustedUid = Process.myUid() + 203

        installPackage(IpcContract.SYSTEMUI_PACKAGE, sysUiUid, ApplicationInfo.FLAG_SYSTEM)
        installPackage("com.google.android.apps.nexuslauncher", launcherUid, ApplicationInfo.FLAG_SYSTEM)
        installPackage("com.android.launcher3", fakeLauncherUid, flags = 0)
        installPackage("com.evil.spoof", untrustedUid, flags = 0)

        val received = mutableListOf<ProcessHealthReport>()
        val receiver = IpcContract.registerHealthReportReceiver(context) { report ->
            received.add(report)
        }
        assertNotNull(receiver)

        val payload = HookHealthReport.writeToIntent(
            intent = Intent(IpcContract.ACTION_HEALTH_REPORT),
            processName = IpcContract.SYSTEMUI_PACKAGE,
            snapshots = listOf(FeatureHealthSnapshot("Test", 0, 0L, false)),
            reportedAtMillis = 99L,
        )

        var currentSender = 1000
        IpcContract.senderUidResolverForTest = { currentSender }

        receiver.onReceive(context, payload)
        currentSender = sysUiUid
        receiver.onReceive(context, payload)
        currentSender = launcherUid
        receiver.onReceive(context, payload)
        currentSender = fakeLauncherUid
        receiver.onReceive(context, payload)
        currentSender = untrustedUid
        receiver.onReceive(context, payload)

        assertEquals(3, received.size)
        context.unregisterReceiver(receiver)
    }

    @Test
    fun testSecureReceiverRoutesHealthRequestOnlyForTrustedModuleAndBlocksLaunchers() {
        val moduleUid = Process.myUid() + 50
        val launcherUid = Process.myUid() + 300
        val untrustedUid = Process.myUid() + 301

        installPackage("com.google.android.apps.nexuslauncher", launcherUid, ApplicationInfo.FLAG_SYSTEM)
        installPackage("com.evil.app", untrustedUid, flags = 0)

        val verifiedSettings = mutableListOf<String?>()
        val healthRequesterUids = mutableListOf<Int>()

        val registered = IpcContract.registerSecureReceiver(
            context = context,
            moduleUid = moduleUid,
            onVerifiedBroadcast = { intent -> verifiedSettings.add(intent.action) },
            onHealthReportRequested = { uid -> healthRequesterUids.add(uid) },
        )
        assertTrue(registered)

        val entry = shadowOf(context as Application).registeredReceivers.last { wrapper ->
            wrapper.intentFilter.hasAction(IpcContract.ACTION_REQUEST_HEALTH_REPORT)
        }
        val requestIntent = Intent(IpcContract.ACTION_REQUEST_HEALTH_REPORT)

        var currentSender = moduleUid
        IpcContract.senderUidResolverForTest = { currentSender }

        entry.broadcastReceiver.onReceive(context, requestIntent)
        currentSender = launcherUid
        entry.broadcastReceiver.onReceive(context, requestIntent)
        currentSender = untrustedUid
        entry.broadcastReceiver.onReceive(context, requestIntent)

        assertEquals(listOf(moduleUid), healthRequesterUids)
        assertTrue(verifiedSettings.isEmpty())
    }
}
