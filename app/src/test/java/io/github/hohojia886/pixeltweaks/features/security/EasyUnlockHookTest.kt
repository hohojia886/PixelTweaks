package io.github.hohojia886.pixeltweaks.features.security

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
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
class EasyUnlockHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        EasyUnlockHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testInitialLoadAndBroadcastUpdates() {
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_EASY_UNLOCK, false)
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, true)
        ModuleSettings.putForTest(PreferenceKeys.EXPECTED_PASS_LEN, 6)

        val classLoader = mock(ClassLoader::class.java)
        EasyUnlockHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        assertFalse(EasyUnlockHook.isEnabled)
        assertTrue(EasyUnlockHook.isBypassActive)
        assertEquals(6, EasyUnlockHook.learnedPinLength)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_EASY_UNLOCK, true)
                putExtra(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, false)
                putExtra(PreferenceKeys.EXPECTED_PASS_LEN, 4)
            }
        )

        assertTrue(EasyUnlockHook.isEnabled)
        assertFalse(EasyUnlockHook.isBypassActive)
        assertEquals(4, EasyUnlockHook.learnedPinLength)
    }

    @Test
    fun testIsCredentialCheckSuccess() {
        assertTrue(EasyUnlockHook.isCredentialCheckSuccess(true, null, null))
        assertFalse(EasyUnlockHook.isCredentialCheckSuccess(false, null, null))
        assertTrue(EasyUnlockHook.isCredentialCheckSuccess(Any(), 0, null))
        assertFalse(EasyUnlockHook.isCredentialCheckSuccess(Any(), -1, null))
        assertTrue(EasyUnlockHook.isCredentialCheckSuccess(Any(), null, true))
        assertFalse(EasyUnlockHook.isCredentialCheckSuccess(Any(), null, false))
        assertFalse(EasyUnlockHook.isCredentialCheckSuccess(Any(), -1, false))
    }

    @Suppress("unused")
    private class FakeCredential(private val pin: Boolean) {
        fun isPin(): Boolean = pin
    }

    @Test
    fun testShouldSpoofSixDigitPinRespectsUnlockAndRebootBypassPolicy() {
        EasyUnlockHook.isEnabled = true
        EasyUnlockHook.learnedPinLength = 6
        EasyUnlockHook.isBypassActive = false
        EasyUnlockHook.isFirstUnlockDone = false
        assertFalse(EasyUnlockHook.shouldSpoofSixDigitPin())

        EasyUnlockHook.isFirstUnlockDone = true
        assertTrue(EasyUnlockHook.shouldSpoofSixDigitPin())

        EasyUnlockHook.isFirstUnlockDone = false
        EasyUnlockHook.isBypassActive = true
        assertTrue(EasyUnlockHook.shouldSpoofSixDigitPin())

        EasyUnlockHook.learnedPinLength = 4
        assertFalse(EasyUnlockHook.shouldSpoofSixDigitPin())
    }

    @Test
    fun testIsPinCredentialExcludesPatternsAndNonDigitPasswords() {
        assertFalse(EasyUnlockHook.isPinCredential(null))
        assertTrue(EasyUnlockHook.isPinCredential(FakeCredential(pin = true)))
        assertFalse(EasyUnlockHook.isPinCredential(FakeCredential(pin = false)))
        assertTrue(EasyUnlockHook.isPinCredential("123456"))
        assertFalse(EasyUnlockHook.isPinCredential("password123"))
        assertTrue(EasyUnlockHook.isPinCredential("0451".toByteArray()))
        assertFalse(EasyUnlockHook.isPinCredential("ab12".toByteArray()))
    }

    @Test
    fun testWorkProfileExcludedAndWrongPinKeepsAutoConfirmConsistent() {
        EasyUnlockHook.isEnabled = true
        EasyUnlockHook.learnedPinLength = 6
        EasyUnlockHook.isBypassActive = true

        assertTrue(EasyUnlockHook.shouldSpoofAutoConfirm(emptyList()))
        assertTrue(EasyUnlockHook.shouldSpoofAutoConfirm(listOf(0)))
        assertFalse(EasyUnlockHook.shouldSpoofAutoConfirm(listOf(10)))
        assertFalse(EasyUnlockHook.shouldSpoofSixDigitPin(listOf(10)))

        // Failed PIN verification must not disable getPinLength() spoofing mid-bouncer
        // while Compose Bouncer still caches isAutoConfirmEnabled = true.
        assertFalse(EasyUnlockHook.isCredentialCheckSuccess(Any(), -1, false))
        assertEquals(6, EasyUnlockHook.learnedPinLength)
        assertTrue(EasyUnlockHook.shouldSpoofAutoConfirm(listOf(0)))
        assertTrue(EasyUnlockHook.shouldSpoofSixDigitPin(listOf(0)))

        EasyUnlockHook.commitLearnedLength(4, "PostLockoutManualEntry")
        assertEquals(4, EasyUnlockHook.learnedPinLength)
        assertTrue(EasyUnlockHook.isFirstUnlockDone)
        assertTrue(EasyUnlockHook.shouldSpoofAutoConfirm(listOf(0)))
        assertFalse(EasyUnlockHook.shouldSpoofSixDigitPin(listOf(0)))
    }

    @Test
    fun testDeferredPinLengthSaveIsPreservedAcrossStaleSettingsSnapshot() {
        // ProcessRuntime.currentContext is null in unit tests, so save is deferred.
        EasyUnlockHook.commitLearnedLength(8, "DirectBoot")
        assertEquals(8, EasyUnlockHook.learnedPinLength)
        assertEquals(8, EasyUnlockHook.pendingLengthToSave)

        ModuleSettings.putForTest(PreferenceKeys.ENABLE_EASY_UNLOCK, true)
        ModuleSettings.putForTest(PreferenceKeys.EXPECTED_PASS_LEN, 4)
        EasyUnlockHook.applySettingsSnapshot(ModuleSettings)

        assertEquals(8, EasyUnlockHook.learnedPinLength)
    }
}
