package io.github.hohojia886.pixeltweaks.features.gestures

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.view.MotionEvent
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DoubleTapToSleepHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        DoubleTapToSleepHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testInitialLoadAndReactiveBroadcastUpdates() {
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_DT_LAUNCHER, false)
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_DT_LOCKSCREEN, true)
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_DT_STATUSBAR, false)

        val classLoader = mock(ClassLoader::class.java)
        DoubleTapToSleepHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        assertFalse(DoubleTapToSleepHook.isDtLauncherEnabled)
        assertTrue(DoubleTapToSleepHook.isDtLockscreenEnabled)
        assertFalse(DoubleTapToSleepHook.isDtStatusbarEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_DT_LAUNCHER, true)
                putExtra(PreferenceKeys.ENABLE_DT_LOCKSCREEN, false)
                putExtra(PreferenceKeys.ENABLE_DT_STATUSBAR, true)
            }
        )

        assertTrue(DoubleTapToSleepHook.isDtLauncherEnabled)
        assertFalse(DoubleTapToSleepHook.isDtLockscreenEnabled)
        assertTrue(DoubleTapToSleepHook.isDtStatusbarEnabled)
    }

    @Suppress("unused")
    private open class FakeStatusBarWithBoth {
        fun onInterceptTouchEvent(ev: MotionEvent): Boolean = false
        fun onTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Suppress("unused")
    private class FakeStatusBarDispatchOnly {
        fun dispatchTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Suppress("unused")
    private interface FakeAbstractStatusBar {
        fun onTouchEvent(ev: MotionEvent): Boolean
    }

    @Test
    fun testResolveStatusBarTouchMethodPrioritizesOnTouchEventAndSkipsAbstract() {
        assertEquals("onTouchEvent", DoubleTapToSleepHook.resolveStatusBarTouchMethod(FakeStatusBarWithBoth::class.java)?.name)
        assertEquals("dispatchTouchEvent", DoubleTapToSleepHook.resolveStatusBarTouchMethod(FakeStatusBarDispatchOnly::class.java)?.name)
        assertNull(DoubleTapToSleepHook.resolveStatusBarTouchMethod(FakeAbstractStatusBar::class.java))
    }

    @Test
    fun testIsDragExceededDetectsMovementBeyondTouchSlop() {
        assertFalse(DoubleTapToSleepHook.isDragExceeded(3f, 4f, 8f))
        assertFalse(DoubleTapToSleepHook.isDragExceeded(0f, 8f, 8f))
        assertTrue(DoubleTapToSleepHook.isDragExceeded(6f, 6f, 8f))
        assertTrue(DoubleTapToSleepHook.isDragExceeded(15f, 0f, 8f))
    }
}
