package io.github.hohojia886.pixeltweaks.features.statusbar

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.service.notification.StatusBarNotification
import android.view.View
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.shadows.ShadowLooper
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HideVpnIconHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences
    private lateinit var context: Context

    @Suppress("unused")
    private class FakeComposeIconViewModel(private val slot: String) {
        fun getSlotName(): String = slot
    }

    @Suppress("unused")
    private class FakeSystemStatusBarIconView(
        context: Context,
        private val slotValue: String?,
        private val sbn: StatusBarNotification?,
    ) : View(context) {
        fun getSlot(): String? = slotValue
        fun getNotification(): StatusBarNotification? = sbn
    }

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        HideVpnIconHook.resetForTest()

        context = ApplicationProvider.getApplicationContext()
        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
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
    fun testAdGuardConflictNotificationWithVpnTextIsNeverMatched() {
        val adGuardSbn = mock(StatusBarNotification::class.java)
        whenever(adGuardSbn.packageName).thenReturn("com.adguard.android")

        val adGuardNotificationView = FakeSystemStatusBarIconView(
            context = context,
            slotValue = "vpn",
            sbn = adGuardSbn,
        ).apply {
            contentDescription = "AdGuard: Local VPN paused by Google VPN"
        }

        val pureSystemVpnView = FakeSystemStatusBarIconView(
            context = context,
            slotValue = "vpn",
            sbn = null,
        ).apply {
            contentDescription = "VPN active"
        }

        val unrelatedStatusView = FakeSystemStatusBarIconView(
            context = context,
            slotValue = "wifi",
            sbn = null,
        ).apply {
            contentDescription = "VPN tunnel ready"
        }

        assertFalse(HideVpnIconHook.isStrictSystemVpnView(adGuardNotificationView))
        assertFalse(HideVpnIconHook.isStrictSystemVpnView(unrelatedStatusView))
        assertTrue(HideVpnIconHook.isStrictSystemVpnView(pureSystemVpnView))
    }
}
