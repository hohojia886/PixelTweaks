package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.os.Bundle
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemotePrefProviderTest {

    private lateinit var provider: RemotePrefProvider
    private lateinit var context: Context

    @Before
    fun setUp() {
        ShadowBinder.reset()
        context = ApplicationProvider.getApplicationContext()
        provider = Robolectric.setupContentProvider(RemotePrefProvider::class.java)
        val deCtx = context.createDeviceProtectedStorageContext()
        deCtx.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        ShadowBinder.reset()
    }

    @Test
    fun testIsValidExternalWriteStrictlyValidatesKeysTypesAndRanges() {
        assertTrue(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, 4))
        assertTrue(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, 6))
        assertTrue(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, 16))
        assertTrue(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.IS_FIRST_UNLOCK_DONE, true))

        // Out-of-range or mismatched types must be rejected.
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, 3))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, 17))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXPECTED_PASS_LEN, "6"))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.IS_FIRST_UNLOCK_DONE, 1))

        // Sensitive security and internal module keys are disallowed externally.
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.ALLOW_DOWNGRADE, true))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.BYPASS_SIGNATURE, true))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXTRA_BATTERY_CYCLES, 50))
        assertFalse(RemotePrefProvider.isValidExternalWrite(PreferenceKeys.EXTRA_KEY, "k"))
    }

    @Test
    fun testModuleUidWriteBypassesFilterAndReadsBackViaGet() {
        ShadowBinder.setCallingUid(Process.myUid())

        val putPayload = Bundle().apply {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 8)
            putString(PreferenceKeys.APP_LANGUAGE, "zh-TW")
        }
        val putResult = provider.call("put", null, putPayload)
        assertNotNull(putResult)
        assertTrue(putResult.getBoolean("success"))

        val readResult = provider.call("get", null, null)
        assertNotNull(readResult)
        assertEquals(true, readResult.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))
        assertEquals(8, readResult.getInt(PreferenceKeys.EXPECTED_PASS_LEN))
        assertEquals("zh-TW", readResult.getString(PreferenceKeys.APP_LANGUAGE))
    }

    private fun installPackage(pkg: String, uid: Int, flags: Int) {
        val pm = shadowOf(context.packageManager)
        pm.setPackagesForUid(uid, pkg)
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = android.content.pm.ApplicationInfo().apply {
                    packageName = pkg
                    this.uid = uid
                    this.flags = flags
                }
            }
        )
    }

    @Test
    fun testTrustedSystemUiExternalWriteAcceptsValidPinLengthAndDropsBlockedKeys() {
        val systemUiUid = Process.myUid() + 100
        installPackage(IpcContract.SYSTEMUI_PACKAGE, systemUiUid, android.content.pm.ApplicationInfo.FLAG_SYSTEM)
        ShadowBinder.setCallingUid(systemUiUid)

        val attempt = Bundle().apply {
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
            putBoolean(PreferenceKeys.IS_FIRST_UNLOCK_DONE, true)
            putBoolean(PreferenceKeys.BYPASS_SIGNATURE, true)
            putInt(PreferenceKeys.EXTRA_BATTERY_CYCLES, 123)
        }
        val res = provider.call("put", null, attempt)
        assertNotNull(res)

        val systemUiRead = provider.call("get", null, null)
        assertNotNull(systemUiRead)
        assertEquals(6, systemUiRead.getInt(PreferenceKeys.EXPECTED_PASS_LEN))
        assertTrue(systemUiRead.getBoolean(PreferenceKeys.IS_FIRST_UNLOCK_DONE))
        assertFalse(systemUiRead.containsKey(PreferenceKeys.BYPASS_SIGNATURE))
        assertFalse(systemUiRead.containsKey(PreferenceKeys.EXTRA_BATTERY_CYCLES))
    }

    @Test
    fun testNonSystemLauncherAndSub1000UidAreBlocked() {
        val fakeLauncherUid = Process.myUid() + 150
        installPackage("com.android.launcher3", fakeLauncherUid, flags = 0)
        ShadowBinder.setCallingUid(fakeLauncherUid)
        val attempt = Bundle().apply { putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6) }
        assertNull(provider.call("put", null, attempt))
        assertNull(provider.call("get", null, null))

        ShadowBinder.setCallingUid(500)
        assertNull(provider.call("get", null, null))
        assertNull(provider.call("put", null, attempt))
    }

    @Test
    fun testVerifiedSystemLauncherBlockedFromPutAndStrippedOfPinLengthOnGet() {
        ShadowBinder.setCallingUid(Process.myUid())
        provider.call(
            "put",
            null,
            Bundle().apply {
                putBoolean(PreferenceKeys.ENABLE_CLEAR_ALL, true)
                putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
            },
        )

        val launcherUid = Process.myUid() + 160
        installPackage("com.google.android.apps.nexuslauncher", launcherUid, android.content.pm.ApplicationInfo.FLAG_SYSTEM)
        ShadowBinder.setCallingUid(launcherUid)

        assertNull(provider.call("put", null, Bundle().apply { putInt(PreferenceKeys.EXPECTED_PASS_LEN, 8) }))
        val read = provider.call("get", null, null)
        assertNotNull(read)
        assertTrue(read.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))
        assertFalse(read.containsKey(PreferenceKeys.EXPECTED_PASS_LEN))
    }

    @Test
    fun testDialerAndUntrustedPackagesAreBlockedFromWriteAndRead() {
        val dialerUid = Process.myUid() + 200
        shadowOf(context.packageManager).setPackagesForUid(dialerUid, "com.google.android.dialer")
        ShadowBinder.setCallingUid(dialerUid)

        val attempt = Bundle().apply {
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
        }
        assertNull(provider.call("put", null, attempt))
        assertNull(provider.call("get", null, null))
    }

    @Test
    fun testHandlePutBumpsRevisionAutomaticallyWhenOmitted() {
        ShadowBinder.setCallingUid(Process.myUid())

        val firstPut = Bundle().apply {
            putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
        }
        val firstRes = provider.call("put", null, firstPut)
        assertNotNull(firstRes)
        assertTrue(firstRes.getBoolean("success"))

        val firstGet = provider.call("get", null, null)
        assertNotNull(firstGet)
        val rev1 = firstGet.getLong(PreferenceKeys.PREFS_REVISION, 0L)
        assertTrue(rev1 > 0L)

        val secondPut = Bundle().apply {
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
        }
        provider.call("put", null, secondPut)
        val secondGet = provider.call("get", null, null)
        assertNotNull(secondGet)
        val rev2 = secondGet.getLong(PreferenceKeys.PREFS_REVISION, 0L)
        assertTrue(rev2 > rev1)
    }
}
