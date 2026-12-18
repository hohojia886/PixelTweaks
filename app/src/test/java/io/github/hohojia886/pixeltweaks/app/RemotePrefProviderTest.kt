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

    @Test
    fun testTrustedSystemUiExternalWriteAcceptsValidPinLengthAndDropsBlockedKeys() {
        val systemUiUid = Process.myUid() + 100
        shadowOf(context.packageManager).setPackagesForUid(systemUiUid, IpcContract.SYSTEMUI_PACKAGE)
        ShadowBinder.setCallingUid(systemUiUid)

        val attempt = Bundle().apply {
            putInt(PreferenceKeys.EXPECTED_PASS_LEN, 6)
            putBoolean(PreferenceKeys.IS_FIRST_UNLOCK_DONE, true)
            putBoolean(PreferenceKeys.BYPASS_SIGNATURE, true)
            putInt(PreferenceKeys.EXTRA_BATTERY_CYCLES, 123)
        }
        val res = provider.call("put", null, attempt)
        assertNotNull(res)

        ShadowBinder.setCallingUid(Process.myUid())
        val stored = provider.call("get", null, null)
        assertNotNull(stored)
        assertEquals(6, stored.getInt(PreferenceKeys.EXPECTED_PASS_LEN))
        assertTrue(stored.getBoolean(PreferenceKeys.IS_FIRST_UNLOCK_DONE))
        assertFalse(stored.containsKey(PreferenceKeys.BYPASS_SIGNATURE))
        assertFalse(stored.containsKey(PreferenceKeys.EXTRA_BATTERY_CYCLES))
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
