package io.github.hohojia886.pixeltweaks.features.statusbar

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Method
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HideVpnIconHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Suppress("unused")
    private class FakeComposeIconViewModel(private val slot: String) {
        fun getSlotName(): String = slot
    }

    @Suppress("unused")
    private class FakeFieldSlotViewModel(val slotName: String)

    @Suppress("unused")
    private class VpnIconViewModel {
        fun getVisible(): Boolean = true
        fun getIcon(): Any = "native-vpn-icon"
    }

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        HideVpnIconHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @After
    fun tearDown() {
        FeatureHealthGuard.resetForTest()
        HideVpnIconHook.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
    }

    @Test
    fun testReactiveUpdateChangesVpnHideStateAndTriggersComposeBridge() {
        HideVpnIconHook.onHook(
            HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        )
        assertFalse(HideVpnIconHook.isEnabled)
        assertTrue(HideVpnIconHook.composeBridge.isAvailable())
        val initialVersion = HideVpnIconHook.composeBridge.currentVersion

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_HIDE_VPN_ICON)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertTrue(HideVpnIconHook.isEnabled)
        val afterEnableVersion = HideVpnIconHook.composeBridge.currentVersion
        assertTrue(afterEnableVersion > initialVersion)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_HIDE_VPN_ICON)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            }
        )
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertFalse(HideVpnIconHook.isEnabled)
        assertTrue(HideVpnIconHook.composeBridge.currentVersion > afterEnableVersion)
    }

    @Test
    fun testRapidTogglesCoalesceIntoSingleComposeTrigger() {
        HideVpnIconHook.onHook(
            HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        )
        val initialVersion = HideVpnIconHook.composeBridge.currentVersion

        for (enabled in listOf(true, false, true, false, true)) {
            ModuleSettings.applyBroadcast(
                Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                    putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_HIDE_VPN_ICON)
                    putExtra(PreferenceKeys.EXTRA_VALUE, enabled)
                }
            )
        }

        // Delayed coalesced refresh must not have fired synchronously before looper advances.
        assertEquals(initialVersion, HideVpnIconHook.composeBridge.currentVersion)

        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertTrue(HideVpnIconHook.isEnabled)
        assertEquals(initialVersion + 1, HideVpnIconHook.composeBridge.currentVersion)
    }

    @Test
    fun testComposeCircuitsAreIsolated() {
        val listHealth = FeatureHealthGuard.handleFor(HideVpnIconHook.CIRCUIT_COMPOSE_LIST)
        repeat(FeatureHealthGuard.DEFAULT_FAILURE_THRESHOLD) { attempt ->
            listHealth.recordFailure(IllegalStateException("list fault $attempt"))
        }

        assertTrue(listHealth.isTripped)
        assertFalse(FeatureHealthGuard.isTripped(HideVpnIconHook.CIRCUIT_COMPOSE_VM))
    }

    @Test
    fun testComposeIconListFilteringRemovesOnlyVpnWhenEnabledAndRestoresWhenDisabled() {
        val wifi = FakeComposeIconViewModel("wifi")
        val vpn = FakeComposeIconViewModel("vpn")
        val bluetooth = FakeComposeIconViewModel("bluetooth")
        val input = listOf(wifi, vpn, bluetooth)

        HideVpnIconHook.isEnabled = true
        val hiddenList = HideVpnIconHook.filterVpnFromIconList(input) as List<*>
        assertEquals(listOf(wifi, bluetooth), hiddenList)

        HideVpnIconHook.isEnabled = false
        val restoredList = HideVpnIconHook.filterVpnFromIconList(input) as List<*>
        assertEquals(listOf(wifi, vpn, bluetooth), restoredList)
    }

    @Test
    fun testVpnViewModelMatchingHandlesMethodsFieldsAndRejectsNonSystemSlots() {
        assertTrue(HideVpnIconHook.isVpnSystemStatusIconViewModel(FakeComposeIconViewModel("vpn")))
        assertTrue(HideVpnIconHook.isVpnSystemStatusIconViewModel(FakeFieldSlotViewModel("vpn_status")))
        assertTrue(HideVpnIconHook.isVpnSystemStatusIconViewModel(VpnIconViewModel()))
        assertFalse(HideVpnIconHook.isVpnSystemStatusIconViewModel(FakeComposeIconViewModel("adguard_vpn")))
        assertFalse(HideVpnIconHook.isVpnSystemStatusIconViewModel(FakeComposeIconViewModel("wifi")))
        assertFalse(HideVpnIconHook.isVpnSystemStatusIconViewModel(FakeFieldSlotViewModel("VPN notification")))
        assertFalse(HideVpnIconHook.isVpnSystemStatusIconViewModel(null))
    }

    @Test
    fun testVpnIconViewModelHookSuppressesWhenEnabledAndProceedsWhenDisabled() {
        val hookers = mutableMapOf<String, XposedInterface.Hooker>()
        val hookHandle = mock(XposedInterface.HookHandle::class.java)
        whenever(module.hook(any())).thenAnswer { inv ->
            val method = inv.arguments[0] as Method
            val builder = mock(XposedInterface.HookBuilder::class.java)
            whenever(builder.intercept(any())).thenAnswer { hookInv ->
                hookers[method.name] = hookInv.arguments[0] as XposedInterface.Hooker
                hookHandle
            }
            builder
        }
        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.statusbar.systemstatusicons.vpn.ui.viewmodel.VpnIconViewModel") {
                VpnIconViewModel::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        HideVpnIconHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        val visibleChain = mock(XposedInterface.Chain::class.java)
        whenever(visibleChain.proceed()).thenReturn(true)
        val iconChain = mock(XposedInterface.Chain::class.java)
        whenever(iconChain.proceed()).thenReturn("native-vpn-icon")

        HideVpnIconHook.isEnabled = true
        assertEquals(false, hookers.getValue("getVisible").intercept(visibleChain))
        assertNull(hookers.getValue("getIcon").intercept(iconChain))

        HideVpnIconHook.isEnabled = false
        assertEquals(true, hookers.getValue("getVisible").intercept(visibleChain))
        assertEquals("native-vpn-icon", hookers.getValue("getIcon").intercept(iconChain))
    }
}
