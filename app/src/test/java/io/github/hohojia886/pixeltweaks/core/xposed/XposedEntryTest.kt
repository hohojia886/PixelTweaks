package io.github.hohojia886.pixeltweaks.core.xposed

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.hohojia886.pixeltweaks.core.ui.StatusBarTintManager
import io.github.hohojia886.pixeltweaks.features.battery.BatteryPercentHook
import io.github.hohojia886.pixeltweaks.features.battery.EnergyRingHook
import io.github.hohojia886.pixeltweaks.features.battery.LockscreenChargingHook
import io.github.hohojia886.pixeltweaks.features.gestures.DoubleTapToSleepHook
import io.github.hohojia886.pixeltweaks.features.launcher.ClearAllButtonHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.OngoingNotificationPinHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.QsBrightnessHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.QuickSettingsHook
import io.github.hohojia886.pixeltweaks.features.security.EasyUnlockHook
import io.github.hohojia886.pixeltweaks.features.security.PackageManagerHook
import io.github.hohojia886.pixeltweaks.features.security.ScreenshotHook
import io.github.hohojia886.pixeltweaks.features.statusbar.HideVpnIconHook
import io.github.hohojia886.pixeltweaks.features.statusbar.NetworkTrafficHook
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModuleInterface
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class XposedEntryTest {

    @Before
    fun setUp() {
        resetAllSingletons()
    }

    @After
    fun tearDown() {
        resetAllSingletons()
    }

    private fun resetAllSingletons() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        SystemUiEventHub.resetForTest()
        Logger.resetForTest()
        StatusBarTintManager.resetForTest()
        PackageManagerHook.resetForTest()
        ScreenshotHook.resetForTest()
        ClearAllButtonHook.resetForTest()
        DoubleTapToSleepHook.resetForTest()
        EasyUnlockHook.resetForTest()
        QuickSettingsHook.resetForTest()
        QsBrightnessHook.resetForTest()
        OngoingNotificationPinHook.resetForTest()
        LockscreenChargingHook.resetForTest()
        NetworkTrafficHook.resetForTest()
        EnergyRingHook.resetForTest()
        BatteryPercentHook.resetForTest()
        HideVpnIconHook.resetForTest()
    }

    private fun createAttachedEntry(): XposedEntry {
        val framework = mock(XposedInterface::class.java)
        val prefs = mock(SharedPreferences::class.java)
        val hookBuilder = mock(XposedInterface.HookBuilder::class.java)
        val hookHandle = mock(XposedInterface.HookHandle::class.java)

        whenever(framework.frameworkName).thenReturn("Vector")
        whenever(framework.frameworkVersion).thenReturn("1.0")
        whenever(framework.moduleApplicationInfo).thenReturn(ApplicationInfo().apply { uid = 1000 })
        whenever(framework.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
        whenever(framework.hook(any())).thenReturn(hookBuilder)
        whenever(hookBuilder.intercept(any())).thenReturn(hookHandle)

        return XposedEntry().apply {
            attachFramework(framework) {}
        }
    }

    private fun mockLoadedParam(isSystemServer: Boolean, processName: String): XposedModuleInterface.ModuleLoadedParam {
        val param = mock(XposedModuleInterface.ModuleLoadedParam::class.java)
        whenever(param.isSystemServer).thenReturn(isSystemServer)
        whenever(param.processName).thenReturn(processName)
        return param
    }

    private fun mockPackageReadyParam(
        packageName: String,
        classLoader: ClassLoader,
        isFirstPackage: Boolean,
    ): XposedModuleInterface.PackageReadyParam {
        val param = mock(XposedModuleInterface.PackageReadyParam::class.java)
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            className = "android.app.Application"
            uid = 1000
        }
        whenever(param.packageName).thenReturn(packageName)
        whenever(param.classLoader).thenReturn(classLoader)
        whenever(param.isFirstPackage).thenReturn(isFirstPackage)
        whenever(param.applicationInfo).thenReturn(appInfo)
        return param
    }

    @Test
    fun testOnPackageReadyGuardsDuplicateFirstPackageDispatch() {
        val launcherPkg = "com.google.android.apps.nexuslauncher"
        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenThrow(ClassNotFoundException("test probe"))

        val entry = createAttachedEntry()
        entry.onModuleLoaded(mockLoadedParam(isSystemServer = false, processName = launcherPkg))

        val firstParam = mockPackageReadyParam(launcherPkg, classLoader, isFirstPackage = true)
        entry.onPackageReady(firstParam)
        verify(classLoader, atLeastOnce()).loadClass(any())

        clearInvocations(classLoader)
        val duplicateParam = mockPackageReadyParam(launcherPkg, classLoader, isFirstPackage = true)
        entry.onPackageReady(duplicateParam)
        verifyNoMoreInteractions(classLoader)
    }

    @Test
    fun testOnPackageReadyIgnoresSecondaryNonFirstPackage() {
        val launcherPkg = "com.google.android.apps.nexuslauncher"
        val classLoader = mock(ClassLoader::class.java)

        val entry = createAttachedEntry()
        entry.onModuleLoaded(mockLoadedParam(isSystemServer = false, processName = launcherPkg))

        val secondaryParam = mockPackageReadyParam(launcherPkg, classLoader, isFirstPackage = false)
        entry.onPackageReady(secondaryParam)
        verifyNoInteractions(classLoader)
    }

    @Test
    fun testOnSystemServerStartingGuardsDuplicateDispatch() {
        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenThrow(ClassNotFoundException("test probe"))

        val entry = createAttachedEntry()
        entry.onModuleLoaded(mockLoadedParam(isSystemServer = true, processName = "system_server"))

        val sysParam = mock(XposedModuleInterface.SystemServerStartingParam::class.java)
        whenever(sysParam.classLoader).thenReturn(classLoader)

        entry.onSystemServerStarting(sysParam)
        verify(classLoader, atLeastOnce()).loadClass(any())

        clearInvocations(classLoader)
        entry.onSystemServerStarting(sysParam)
        verifyNoMoreInteractions(classLoader)
    }
}
