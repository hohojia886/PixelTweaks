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
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PackageManagerHookTest {

    private lateinit var module: XposedModule
    private lateinit var classLoader: ClassLoader
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        PackageManagerHook.resetForTest()

        module = mock(XposedModule::class.java)
        classLoader = mock(ClassLoader::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testHookWiring() {
        whenever(classLoader.loadClass(anyString())).thenReturn(Any::class.java)
        PackageManagerHook.onHook(HookContext(module, classLoader, "android", isSystemServer = true))
        verify(classLoader, atLeastOnce()).loadClass(anyString())
    }

    @Test
    fun testIsFeatureActiveWindow() {
        val now = System.currentTimeMillis()
        assertTrue(PackageManagerHook.isFeatureActive(true, now - 1000L))
        assertFalse(PackageManagerHook.isFeatureActive(false, now - 1000L))
        assertFalse(PackageManagerHook.isFeatureActive(true, now - 4 * 60 * 1000L))
    }

    @Test
    fun testExplicitSettingToggleSetsTimestampEvenWithoutTimestampExtra() {
        PackageManagerHook.onHook(HookContext(module, javaClass.classLoader!!, "android", isSystemServer = true))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ALLOW_DOWNGRADE)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )

        assertTrue(PackageManagerHook.isDowngradeEnabled)
        assertTrue(PackageManagerHook.downgradeTimestamp > 0L)
        assertTrue(PackageManagerHook.isFeatureActive(PackageManagerHook.isDowngradeEnabled, PackageManagerHook.downgradeTimestamp))
    }

    @Test
    fun testDecideDensityAction() {
        assertTrue(PackageManagerHook.decideDensityAction(false, true, null)!!)
        assertTrue(PackageManagerHook.decideDensityAction(false, true, false)!!)
        assertFalse(PackageManagerHook.decideDensityAction(false, false, true)!!)
        assertFalse(PackageManagerHook.decideDensityAction(false, false, null)!!)

        assertTrue(PackageManagerHook.decideDensityAction(true, true, null)!!)
        assertTrue(PackageManagerHook.decideDensityAction(true, true, false)!!)
        assertFalse(PackageManagerHook.decideDensityAction(true, false, true)!!)

        assertNull(PackageManagerHook.decideDensityAction(true, false, null))
        assertNull(PackageManagerHook.decideDensityAction(true, false, false))
        assertNull(PackageManagerHook.decideDensityAction(true, true, true))
    }

    @Test
    fun testShouldBypassSignatureRequiresInstallFlow() {
        assertFalse(PackageManagerHook.shouldBypassSignature(false, false))
        assertFalse(PackageManagerHook.shouldBypassSignature(true, false))
        assertFalse(PackageManagerHook.shouldBypassSignature(false, true))
        assertTrue(PackageManagerHook.shouldBypassSignature(true, true))
    }

    @Test
    fun testInstallVerificationNestingAndPostCommitSuspension() {
        assertFalse(PackageManagerHook.isInInstallVerification())

        PackageManagerHook.withInstallVerification {
            assertTrue(PackageManagerHook.isInInstallVerification())
            PackageManagerHook.withoutInstallVerification {
                assertFalse(PackageManagerHook.isInInstallVerification())
            }
            assertTrue(PackageManagerHook.isInInstallVerification())
        }
        assertFalse(PackageManagerHook.isInInstallVerification())
    }

    @Test
    fun testHookNeverLoadsAbstractComputerInterface() {
        whenever(classLoader.loadClass(anyString())).thenAnswer { invocation ->
            val name = invocation.getArgument<String>(0)
            if (name == "com.android.server.pm.Computer") {
                throw AssertionError("Should never attempt to hook abstract Computer interface")
            }
            Any::class.java
        }

        PackageManagerHook.onHook(HookContext(module, classLoader, "android", isSystemServer = true))
    }

    @Test
    fun testIsFeatureActiveMonotonicPrefersMonotonicAnchorAndRejectsExpiredAnchor() {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val futureWallTime = System.currentTimeMillis() + 999_999_999L

        assertFalse(PackageManagerHook.isFeatureActiveMonotonic(false, futureWallTime, nowElapsed))
        assertTrue(PackageManagerHook.isFeatureActiveMonotonic(true, futureWallTime, nowElapsed))

        // Once monotonic elapsed exceeds 3-minute timeout, spoofed future wall clock still cannot keep it active.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(4))
        assertFalse(PackageManagerHook.isFeatureActiveMonotonic(true, futureWallTime, nowElapsed))

        // Negative expired sentinel must always return false even with a valid future wall timestamp.
        assertFalse(PackageManagerHook.isFeatureActiveMonotonic(true, futureWallTime, -1L))
    }

    @Test
    fun testEnablingSecondBypassPreservesFirstBypassTimestampAndDisablingClearsSession() {
        PackageManagerHook.onHook(HookContext(module, javaClass.classLoader!!, "android", isSystemServer = true))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ALLOW_DOWNGRADE)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        val firstTs = PackageManagerHook.downgradeTimestamp
        assertTrue(firstTs > 0L)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.BYPASS_SIGNATURE)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertTrue(PackageManagerHook.isDowngradeEnabled)
        assertTrue(PackageManagerHook.downgradeTimestamp >= firstTs)
        assertTrue(PackageManagerHook.isSignatureBypassEnabled)
        assertTrue(PackageManagerHook.signatureTimestamp > 0L)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.BYPASS_SIGNATURE)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            }
        )
        assertFalse(PackageManagerHook.isSignatureBypassActiveForInstall())
    }

    @Suppress("unused")
    private class FakeInstallPackageHelperEntryOnly {
        fun preparePackageLI(req: Any?) {}
    }

    @Test
    fun testFailsClosedWhenSuspendBoundaryMethodsAreMissing() {
        whenever(classLoader.loadClass(anyString())).thenAnswer { invocation ->
            when (invocation.getArgument<String>(0)) {
                "com.android.server.pm.InstallPackageHelper" -> FakeInstallPackageHelperEntryOnly::class.java
                "com.android.server.pm.ComputerEngine" ->
                    throw AssertionError("Must not load/hook ComputerEngine when install suspend hooks are absent")
                else -> throw ClassNotFoundException(invocation.getArgument(0))
            }
        }
        PackageManagerHook.onHook(HookContext(module, classLoader, "android", isSystemServer = true))
    }
}
