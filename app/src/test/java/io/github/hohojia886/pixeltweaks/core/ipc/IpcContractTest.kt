package io.github.hohojia886.pixeltweaks.core.ipc

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IpcContractTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        IpcContract.resetForTest()
        context = ApplicationProvider.getApplicationContext()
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
    fun testRejectsNegativeUidAndAllowsRootAndModuleUid() {
        val moduleUid = Process.myUid() + 50
        assertFalse(IpcContract.isSenderTrusted(context, -1, moduleUid))
        assertTrue(IpcContract.isSenderTrusted(context, 0, moduleUid, allowLaunchers = false))
        assertTrue(IpcContract.isSenderTrusted(context, 1000, moduleUid, allowLaunchers = false))
        assertTrue(IpcContract.isSenderTrusted(context, moduleUid, moduleUid, allowLaunchers = false))
    }

    @Test
    fun testRejectsNonSystemPackageClaimingVacantLauncherName() {
        val fakeLauncherUid = Process.myUid() + 123
        installPackage("com.android.launcher3", fakeLauncherUid, flags = 0)

        assertFalse(IpcContract.isSenderTrusted(context, fakeLauncherUid, allowLaunchers = false))
        assertFalse(IpcContract.isSenderTrusted(context, fakeLauncherUid, allowLaunchers = true))
    }

    @Test
    fun testVerifiedSystemLauncherAllowedOnlyForSleepRequests() {
        val launcherUid = Process.myUid() + 200
        installPackage("com.google.android.apps.nexuslauncher", launcherUid, ApplicationInfo.FLAG_SYSTEM)

        assertFalse(IpcContract.isSenderTrusted(context, launcherUid, allowLaunchers = false))
        assertTrue(IpcContract.isSenderTrusted(context, launcherUid, allowLaunchers = true))

        val updatedUid = Process.myUid() + 201
        installPackage("com.android.launcher3", updatedUid, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)
        assertFalse(IpcContract.isSenderTrusted(context, updatedUid, allowLaunchers = false))
        assertTrue(IpcContract.isSenderTrusted(context, updatedUid, allowLaunchers = true))
    }
}
