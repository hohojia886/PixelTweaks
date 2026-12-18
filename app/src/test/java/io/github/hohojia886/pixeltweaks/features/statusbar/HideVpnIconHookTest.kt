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
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.After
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

    @Suppress("unused")
    private class FakeStatusBarIconController {
        val calls = mutableListOf<Pair<String, Boolean>>()
        fun setIconVisibility(slot: String, visible: Boolean) {
            calls += slot to visible
            HideVpnIconHook.recordControllerVpnVisibility(slot, visible)
        }
    }

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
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
    fun testInternalControllerSyncDoesNotPoisonLastSystemVpnVisibility() {
        val controller = FakeStatusBarIconController()

        // System reports native VPN icon became visible before hiding is activated.
        HideVpnIconHook.recordControllerVpnVisibility("vpn", true)
        assertEquals(true, HideVpnIconHook.lastSystemVpnVisibility)

        HideVpnIconHook.isEnabled = true
        HideVpnIconHook.syncVpnViaController(controller)

        // Internal hide call must NOT overwrite lastSystemVpnVisibility to false.
        assertEquals(listOf("vpn" to false), controller.calls)
        assertEquals(true, HideVpnIconHook.lastSystemVpnVisibility)

        // Disabling hide restores native VPN visibility using preserved state.
        HideVpnIconHook.isEnabled = false
        HideVpnIconHook.syncVpnViaController(controller)
        assertEquals(listOf("vpn" to false, "vpn" to true), controller.calls)

        // External non-sync visibility drop updates lastSystemVpnVisibility cleanly.
        HideVpnIconHook.recordControllerVpnVisibility("vpn", false)
        assertEquals(false, HideVpnIconHook.lastSystemVpnVisibility)
    }

    @Test
    fun testLegacyCircuitFailureDoesNotTripComposeCircuits() {
        val controllerHealth = FeatureHealthGuard.handleFor(HideVpnIconHook.CIRCUIT_LEGACY_CONTROLLER)
        val legacyViewHealth = FeatureHealthGuard.handleFor(HideVpnIconHook.CIRCUIT_LEGACY_VIEW)

        repeat(FeatureHealthGuard.DEFAULT_FAILURE_THRESHOLD) { attempt ->
            controllerHealth.recordFailure(IllegalStateException("controller fault $attempt"))
            legacyViewHealth.recordFailure(IllegalStateException("legacy view fault $attempt"))
        }

        assertTrue(controllerHealth.isTripped)
        assertTrue(legacyViewHealth.isTripped)
        assertFalse(FeatureHealthGuard.isTripped(HideVpnIconHook.CIRCUIT_COMPOSE_LIST))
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
