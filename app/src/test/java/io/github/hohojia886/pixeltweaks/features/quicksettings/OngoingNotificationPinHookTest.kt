package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.service.notification.StatusBarNotification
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
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OngoingNotificationPinHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences
    private lateinit var hookBuilder: XposedInterface.HookBuilder
    private lateinit var hookHandle: XposedInterface.HookHandle

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        OngoingNotificationPinHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)
        hookBuilder = mock(XposedInterface.HookBuilder::class.java)
        hookHandle = mock(XposedInterface.HookHandle::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
        whenever(module.hook(any())).thenReturn(hookBuilder)
        whenever(hookBuilder.intercept(any())).thenReturn(hookHandle)
    }

    @After
    fun tearDown() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        OngoingNotificationPinHook.resetForTest()
    }

    @Test
    fun testDefaultDisabledAndReactiveBroadcastToggle() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        assertFalse(OngoingNotificationPinHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            },
        )
        assertTrue(OngoingNotificationPinHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            },
        )
        assertFalse(OngoingNotificationPinHook.isEnabled)
    }

    @Test
    fun testSingleShotGuardPreventsDuplicateHooks() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        OngoingNotificationPinHook.onHook(ctx)
        verify(module, times(1)).hook(any())
    }

    @Test
    fun testEvaluateNonDismissableRules() {
        val ongoingSbn = mock(StatusBarNotification::class.java)
        whenever(ongoingSbn.isOngoing).thenReturn(true)
        val regularSbn = mock(StatusBarNotification::class.java)
        whenever(regularSbn.isOngoing).thenReturn(false)

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable(ongoingSbn, false))
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, true))

        OngoingNotificationPinHook.isEnabled = true
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(ongoingSbn, false))
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, false))
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable("not-sbn", false))
    }

    @Test
    fun testCircuitBreakerTripBypassesTransform() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        OngoingNotificationPinHook.isEnabled = true

        val captor = ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        verify(hookBuilder).intercept(captor.capture())

        val ongoingSbn = mock(StatusBarNotification::class.java)
        whenever(ongoingSbn.isOngoing).thenReturn(true)

        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.thisObject).thenReturn(ongoingSbn)
        whenever(chain.proceed()).thenReturn(false)

        assertEquals(true, captor.value.intercept(chain))

        FeatureHealthGuard.handleFor(OngoingNotificationPinHook.name)
            .tripImmediately(IllegalStateException("simulated failure"))
        assertEquals(false, captor.value.intercept(chain))
    }
}
