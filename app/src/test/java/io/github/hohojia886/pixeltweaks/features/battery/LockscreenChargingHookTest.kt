package io.github.hohojia886.pixeltweaks.features.battery

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.BatteryManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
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
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockscreenChargingHookTest {

    private lateinit var context: Context
    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences
    private lateinit var hookBuilder: XposedInterface.HookBuilder
    private lateinit var hookHandle: XposedInterface.HookHandle

    @Suppress("unused")
    private class FakeKeyguardIndicationControllerGoogle(
        val mContext: Context,
        val mLockScreenIndicationView: TextView,
        val mTopIndicationView: TextView,
    ) {
        var refreshCalls = 0
        fun computePowerIndication(): String = "Charging rapidly (80%)"
        fun updateDeviceEntryIndication(animate: Boolean) {
            refreshCalls++
        }
    }

    @Suppress("unused")
    private class FakeKeyguardIndication(var mMessage: CharSequence?)

    @Suppress("unused")
    private class FakeKeyguardIndicationRotateTextViewController(val mView: TextView) {
        fun updateIndication(type: Int, indication: FakeKeyguardIndication, animate: Boolean) {}
    }

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        LockscreenChargingHook.resetForTest()

        context = ApplicationProvider.getApplicationContext()
        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)
        hookBuilder = mock(XposedInterface.HookBuilder::class.java)
        hookHandle = mock(XposedInterface.HookHandle::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
        whenever(module.hook(any())).thenReturn(hookBuilder)
        whenever(hookBuilder.intercept(any())).thenReturn(hookHandle)

        // Seed sticky battery broadcast and BatteryManager current property for Robolectric tests.
        val sticky = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_VOLTAGE, 4210)
            putExtra(BatteryManager.EXTRA_TEMPERATURE, 342)
        }
        context.sendStickyBroadcast(sticky)
        val bm = context.getSystemService(BatteryManager::class.java)
        shadowOf(bm).setIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW, -4_390_000)
    }

    @After
    fun tearDown() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        LockscreenChargingHook.resetForTest()
    }

    private fun mockClassLoader(primary: Boolean): ClassLoader {
        val cl = mock(ClassLoader::class.java)
        whenever(cl.loadClass(any())).thenAnswer { inv ->
            when (val name = inv.getArgument<String>(0)) {
                "com.google.android.systemui.statusbar.KeyguardIndicationControllerGoogle" ->
                    if (primary) FakeKeyguardIndicationControllerGoogle::class.java else throw ClassNotFoundException(name)
                "com.android.systemui.statusbar.KeyguardIndicationController" ->
                    throw ClassNotFoundException(name)
                "com.android.systemui.keyguard.KeyguardIndicationRotateTextViewController" ->
                    FakeKeyguardIndicationRotateTextViewController::class.java
                "com.android.systemui.keyguard.KeyguardIndication" ->
                    FakeKeyguardIndication::class.java
                else -> throw ClassNotFoundException(name)
            }
        }
        return cl
    }

    @Test
    fun testDefaultDisabledAndReactiveBroadcastToggle() {
        val ctx = HookContext(module, mockClassLoader(primary = true), IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        LockscreenChargingHook.onHook(ctx)
        assertFalse(LockscreenChargingHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            },
        )
        assertTrue(LockscreenChargingHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            },
        )
        assertFalse(LockscreenChargingHook.isEnabled)
    }

    @Test
    fun testSingleShotGuardPreventsDuplicateHooks() {
        val ctx = HookContext(module, mockClassLoader(primary = true), IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        LockscreenChargingHook.onHook(ctx)
        LockscreenChargingHook.onHook(ctx)
        verify(module, times(1)).hook(any())
    }

    @Test
    fun testFormatChargingDetailsPolarityUnitsAndEdgeCases() {
        assertEquals(
            "18.5 W \u2022 4.21 V \u2022 4.39 A \u2022 34.2 \u00B0C",
            LockscreenChargingHook.formatChargingDetails(4_390_000, 4210, 342),
        )
        assertEquals(
            "18.5 W \u2022 4.21 V \u2022 4.39 A \u2022 34.2 \u00B0C",
            LockscreenChargingHook.formatChargingDetails(-4_390_000, 4210, 342),
        )
        assertNull(LockscreenChargingHook.formatChargingDetails(Int.MIN_VALUE, 4210, 342))
        assertNull(LockscreenChargingHook.formatChargingDetails(2_000_000, 0, 342))
        assertNull(LockscreenChargingHook.formatChargingDetails(2_000_000, -100, 342))
        assertEquals(
            "8.4 W \u2022 4.20 V \u2022 2.00 A",
            LockscreenChargingHook.formatChargingDetails(2_000_000, 4200, Int.MIN_VALUE),
        )
    }

    @Test
    fun testAppendChargingDetailsGuards() {
        val details = "18.5 W \u2022 4.21 V \u2022 4.39 A \u2022 34.2 \u00B0C"
        LockscreenChargingHook.isEnabled = false
        assertEquals("Charging (80%)", LockscreenChargingHook.appendChargingDetails("Charging (80%)", details))

        LockscreenChargingHook.isEnabled = true
        assertEquals("", LockscreenChargingHook.appendChargingDetails("", details))
        assertEquals("   ", LockscreenChargingHook.appendChargingDetails("   ", details))
        assertEquals("Charging (80%)", LockscreenChargingHook.appendChargingDetails("Charging (80%)", null))

        val combined = LockscreenChargingHook.appendChargingDetails("Charging (80%)", details)
        assertEquals("Charging (80%)\n$details", combined)
        assertEquals(combined, LockscreenChargingHook.appendChargingDetails(combined, details))
    }

    @Test
    fun testSyncIndicationViewMaxLinesPreservesUntouchedAndRestoresStock() {
        val view = TextView(context).apply { maxLines = 2 }

        // Disabled from the start must never touch view.maxLines.
        LockscreenChargingHook.isEnabled = false
        LockscreenChargingHook.syncIndicationViewMaxLines(view)
        assertEquals(2, view.maxLines)

        // Enabling expands to Int.MAX_VALUE while remembering stock value 2.
        LockscreenChargingHook.isEnabled = true
        LockscreenChargingHook.syncIndicationViewMaxLines(view)
        assertEquals(Int.MAX_VALUE, view.maxLines)

        // Disabling restores stock value 2.
        LockscreenChargingHook.isEnabled = false
        LockscreenChargingHook.syncIndicationViewMaxLines(view)
        assertEquals(2, view.maxLines)
    }

    @Test
    fun testPrimaryControllerHookTransformsResultAndRefreshesViews() {
        val lockView = TextView(context).apply { maxLines = 2 }
        val topView = TextView(context).apply { maxLines = 1 }
        val controller = FakeKeyguardIndicationControllerGoogle(context, lockView, topView)

        val ctx = HookContext(module, mockClassLoader(primary = true), IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        LockscreenChargingHook.onHook(ctx)

        val captor = ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        verify(hookBuilder).intercept(captor.capture())

        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.thisObject).thenReturn(controller)
        whenever(chain.proceed()).thenReturn("Charging rapidly (80%)")

        assertEquals("Charging rapidly (80%)", captor.value.intercept(chain))
        assertEquals(2, lockView.maxLines)
        assertEquals(1, topView.maxLines)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            },
        )
        val result = captor.value.intercept(chain) as String
        assertEquals(
            "Charging rapidly (80%)\n18.5 W \u2022 4.21 V \u2022 4.39 A \u2022 34.2 \u00B0C",
            result,
        )
        assertEquals(Int.MAX_VALUE, lockView.maxLines)
        assertEquals(Int.MAX_VALUE, topView.maxLines)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            },
        )
        assertEquals(2, lockView.maxLines)
        assertEquals(1, topView.maxLines)
        assertEquals(2, controller.refreshCalls)
    }

    @Test
    fun testRotateControllerFallbackHookUpdatesBatteryIndicationOnly() {
        val view = TextView(context).apply { maxLines = 2 }
        val rotateController = FakeKeyguardIndicationRotateTextViewController(view)
        val ctx = HookContext(module, mockClassLoader(primary = false), IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        LockscreenChargingHook.onHook(ctx)
        LockscreenChargingHook.isEnabled = true

        val captor = ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        verify(hookBuilder).intercept(captor.capture())

        val nonBatteryIndication = FakeKeyguardIndication("Unlock with fingerprint")
        val nonBatteryChain = mock(XposedInterface.Chain::class.java)
        whenever(nonBatteryChain.thisObject).thenReturn(rotateController)
        whenever(nonBatteryChain.args).thenReturn(listOf(1, nonBatteryIndication, false))
        whenever(nonBatteryChain.proceed()).thenReturn(null)
        captor.value.intercept(nonBatteryChain)
        assertEquals("Unlock with fingerprint", nonBatteryIndication.mMessage)

        val batteryIndication = FakeKeyguardIndication("Charging (80%)")
        val batteryChain = mock(XposedInterface.Chain::class.java)
        whenever(batteryChain.thisObject).thenReturn(rotateController)
        whenever(batteryChain.args).thenReturn(listOf(3, batteryIndication, false))
        whenever(batteryChain.proceed()).thenReturn(null)
        captor.value.intercept(batteryChain)
        assertEquals(
            "Charging (80%)\n18.5 W \u2022 4.21 V \u2022 4.39 A \u2022 34.2 \u00B0C",
            batteryIndication.mMessage.toString(),
        )
        assertEquals(Int.MAX_VALUE, view.maxLines)
    }
}
