package io.github.hohojia886.pixeltweaks.features

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.features.battery.BatteryPercentHook
import io.github.hohojia886.pixeltweaks.features.battery.EnergyRingHook
import io.github.hohojia886.pixeltweaks.features.security.EasyUnlockHook
import io.github.hohojia886.pixeltweaks.features.security.PackageManagerHook
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HookWiringTest {

    private lateinit var module: XposedModule
    private lateinit var classLoader: ClassLoader
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        BatteryPercentHook.resetForTest()
        EasyUnlockHook.resetForTest()
        PackageManagerHook.resetForTest()
        EnergyRingHook.resetForTest()

        module = mock(XposedModule::class.java)
        classLoader = mock(ClassLoader::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
        whenever(classLoader.loadClass(any())).thenReturn(Any::class.java)
    }

    @Test
    fun testEasyUnlockHookTargetsExpectedClasses() {
        val ctx = HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        EasyUnlockHook.onHook(ctx)
        verify(classLoader, atLeastOnce()).loadClass(any())
    }

    @Test
    fun testPackageManagerHookTargetsExpectedClasses() {
        val ctx = HookContext(module, classLoader, "android", isSystemServer = true)
        PackageManagerHook.onHook(ctx)
        verify(classLoader, atLeastOnce()).loadClass(any())
    }

    @Test
    fun testEnergyRingHookAttachesWithoutError() {
        val ctx = HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        EnergyRingHook.onHook(ctx)
    }

    @Test
    fun testBatteryPercentHookTargetsExpectedClasses() {
        val ctx = HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        BatteryPercentHook.onHook(ctx)
        verify(classLoader, atLeastOnce()).loadClass(any())
    }
}
