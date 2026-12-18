package io.github.hohojia886.pixeltweaks.core.xposed

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.app.RemotePrefProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProcessRuntimeTest {

    private lateinit var appContext: Context
    private lateinit var module: XposedModule

    @Before
    fun setup() {
        ProcessRuntime.resetForTest()
        ModuleSettings.resetForTest()
        appContext = ApplicationProvider.getApplicationContext()
        appContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) { clear() }

        module = mock(XposedModule::class.java)
        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        val hookBuilder = mock(XposedInterface.HookBuilder::class.java)
        val hookHandle = mock(XposedInterface.HookHandle::class.java)
        whenever(module.hook(any())).thenReturn(hookBuilder)
        whenever(hookBuilder.intercept(any())).thenReturn(hookHandle)
    }

    @Test
    fun testInitForAppInstallsMultiAnchorHooksWithoutCrashing() {
        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenThrow(ClassNotFoundException("test probe"))

        ProcessRuntime.initForApp(module, classLoader, "com.example.App")
        assertEquals(1000, ProcessRuntime.moduleUid)
    }

    @Test
    fun testNotifyContextAvailableBindsContextReconcilesDeAndFiresCallbacks() {
        Robolectric.setupContentProvider(RemotePrefProvider::class.java, IpcContract.PROVIDER_AUTHORITY)
        appContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) {
                putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
                putLong(PreferenceKeys.PREFS_REVISION, 42L)
            }

        var observedVpnInsideCallback = false
        var callbackCount = 0
        ProcessRuntime.onContextReady { ctx ->
            callbackCount++
            observedVpnInsideCallback = ModuleSettings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)
            assertNotNull(ctx)
        }

        ProcessRuntime.notifyContextAvailable(appContext)
        // Second notification must be idempotent
        ProcessRuntime.notifyContextAvailable(appContext)

        assertEquals(1, callbackCount)
        assertTrue(observedVpnInsideCallback)
        assertNotNull(ProcessRuntime.currentContext)

        // Receivers registered on Application context should receive IPC sync intents cleanly
        val registeredReceivers = shadowOf(appContext as Application).registeredReceivers
        assertTrue(registeredReceivers.isNotEmpty())
    }

    @Test
    fun testDeferredDeReconciliationRetriesSyncAfterInitialFailureAndResetsCleanly() {
        ProcessRuntime.deRetryDelaysMs = listOf(40L, 120L)

        // Bind Context before RemotePrefProvider is ready so initial DE reconciliation returns false
        ProcessRuntime.notifyContextAvailable(appContext)
        kotlin.test.assertFalse(ModuleSettings.isDeReconciled)

        // Bring provider & DE storage online shortly after ProcessRuntime binds
        Robolectric.setupContentProvider(RemotePrefProvider::class.java, IpcContract.PROVIDER_AUTHORITY)
        appContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) {
                putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
                putLong(PreferenceKeys.PREFS_REVISION, 77L)
            }

        val deadlineMs = System.currentTimeMillis() + 3000L
        while (!ModuleSettings.isDeReconciled && System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(20L)
        }

        assertTrue(ModuleSettings.isDeReconciled)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON))

        ProcessRuntime.resetForTest()
        assertEquals(listOf(1500L, 5000L, 12000L), ProcessRuntime.deRetryDelaysMs)
        kotlin.test.assertNull(ProcessRuntime.currentContext)
    }
}
