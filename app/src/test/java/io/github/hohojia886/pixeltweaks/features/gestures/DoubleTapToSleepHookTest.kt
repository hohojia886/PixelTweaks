package io.github.hohojia886.pixeltweaks.features.gestures

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.view.MotionEvent
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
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
        FeatureHealthGuard.resetForTest()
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

    @Test
    fun testEvaluateDoubleTapDownDeduplicatesSameDownTimeAndEnforcesMinMaxIntervals() {
        // 1. Initial single tap establishes pending anchor.
        assertFalse(DoubleTapToSleepHook.evaluateDoubleTapDown(1000L, 1000L, 100f, 100f, 80f))

        // 2. Duplicate callback with identical hardware MotionEvent.downTime (e.g., multi-pass hook) must NOT fire!
        assertFalse(DoubleTapToSleepHook.evaluateDoubleTapDown(1000L, 1080L, 100f, 100f, 80f))

        // 3. Too-fast bounce (< 40ms) must be rejected and advance anchor.
        assertFalse(DoubleTapToSleepHook.evaluateDoubleTapDown(1025L, 1025L, 100f, 100f, 80f))

        // 4. Slow tap (> 400ms) resets anchor instead of firing.
        assertFalse(DoubleTapToSleepHook.evaluateDoubleTapDown(1500L, 1500L, 100f, 100f, 80f))

        // 5. Legitimate second tap (200ms after 1500L) within slop triggers sleep and clears anchor.
        assertTrue(DoubleTapToSleepHook.evaluateDoubleTapDown(1700L, 1700L, 110f, 105f, 80f))

        // 6. Immediate subsequent tap starts fresh sequence rather than firing.
        assertFalse(DoubleTapToSleepHook.evaluateDoubleTapDown(1850L, 1850L, 110f, 105f, 80f))
    }

    @Test
    fun testOnHookPreventsDuplicateInstallationsUntilReset() {
        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenThrow(ClassNotFoundException("test probe"))

        val launcherCtx = HookContext(
            module,
            classLoader,
            "com.google.android.apps.nexuslauncher",
            isSystemServer = false,
        )

        DoubleTapToSleepHook.onHook(launcherCtx)
        verify(classLoader, atLeastOnce()).loadClass(any())

        clearInvocations(classLoader)
        DoubleTapToSleepHook.onHook(launcherCtx)
        verifyNoMoreInteractions(classLoader)

        DoubleTapToSleepHook.resetForTest()
        DoubleTapToSleepHook.onHook(launcherCtx)
        verify(classLoader, atLeastOnce()).loadClass(any())
    }

    @Suppress("unused")
    private open class FakePagedView : android.view.ViewGroup(null) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
        override fun onTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Suppress("unused")
    private class FakeWorkspaceInherited : FakePagedView()

    @Suppress("unused")
    private class FakeWorkspaceDirect : FakePagedView() {
        override fun onTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Suppress("unused")
    private class FakeWorkspaceInterceptOnly : android.view.ViewGroup(null) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = false
    }

    @Suppress("unused")
    private class FakeStatusBarKeyguardViewManager {
        fun showPrimaryBouncer(scrim: Boolean) {}
        fun reset(hideBouncerWhenShowing: Boolean) {}
        fun hidePrimaryBouncer(destroyView: Boolean) {}
        fun hide(startTime: Long, fadeoutDuration: Long) {}
    }

    @Test
    fun testResolveLauncherTouchMethodPrefersWorkspaceAndInheritedPagedViewOnTouchEvent() {
        val direct = DoubleTapToSleepHook.resolveLauncherTouchMethod(FakeWorkspaceDirect::class.java)
        assertEquals(FakeWorkspaceDirect::class.java, direct?.declaringClass)
        assertEquals("onTouchEvent", direct?.name)

        val inherited = DoubleTapToSleepHook.resolveLauncherTouchMethod(FakeWorkspaceInherited::class.java)
        assertEquals(FakePagedView::class.java, inherited?.declaringClass)
        assertEquals("onTouchEvent", inherited?.name)

        assertNull(DoubleTapToSleepHook.resolveLauncherTouchMethod(FakeWorkspaceInterceptOnly::class.java))
        assertNull(DoubleTapToSleepHook.resolveLauncherTouchMethod(android.view.View::class.java))
    }

    @Test
    fun testLongPressUpClearsPendingTapAndPreventsFalseDoubleTap() {
        val view = android.view.View(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        DoubleTapToSleepHook.lastWakeTime = 0L

        val baseTime = android.os.SystemClock.uptimeMillis()
        val down1 = MotionEvent.obtain(baseTime, baseTime, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        val longUp = MotionEvent.obtain(baseTime, baseTime + 300L, MotionEvent.ACTION_UP, 100f, 100f, 0)
        try {
            assertFalse(DoubleTapToSleepHook.processTouchForTest(down1, view, isLauncher = true))
            assertFalse(DoubleTapToSleepHook.processTouchForTest(longUp, view, isLauncher = true))
        } finally {
            down1.recycle()
            longUp.recycle()
        }

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(150L))
        val down2Time = android.os.SystemClock.uptimeMillis()
        val down2 = MotionEvent.obtain(down2Time, down2Time, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        val shortUp = MotionEvent.obtain(down2Time, down2Time + 60L, MotionEvent.ACTION_UP, 100f, 100f, 0)
        try {
            // Long-press cleared the prior tap, so this starts a fresh sequence.
            assertFalse(DoubleTapToSleepHook.processTouchForTest(down2, view, isLauncher = true))
            assertFalse(DoubleTapToSleepHook.processTouchForTest(shortUp, view, isLauncher = true))
        } finally {
            down2.recycle()
            shortUp.recycle()
        }

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(150L))
        val down3Time = android.os.SystemClock.uptimeMillis()
        val down3 = MotionEvent.obtain(down3Time, down3Time, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        try {
            assertTrue(DoubleTapToSleepHook.processTouchForTest(down3, view, isLauncher = true))
        } finally {
            down3.recycle()
        }
    }

    @Test
    fun testBouncerResetFalsePreservesShowingWhileResetTrueHidePrimaryBouncerAndHideClearIt() {
        val hookers = mutableMapOf<String, io.github.libxposed.api.XposedInterface.Hooker>()
        val hookHandle = mock(io.github.libxposed.api.XposedInterface.HookHandle::class.java)
        whenever(module.hook(any())).thenAnswer { inv ->
            val method = inv.arguments[0] as java.lang.reflect.Method
            val builder = mock(io.github.libxposed.api.XposedInterface.HookBuilder::class.java)
            whenever(builder.intercept(any())).thenAnswer { hookInv ->
                hookers[method.name] = hookInv.arguments[0] as io.github.libxposed.api.XposedInterface.Hooker
                hookHandle
            }
            builder
        }

        val classLoader = mock(ClassLoader::class.java)
        whenever(classLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager") {
                FakeStatusBarKeyguardViewManager::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        DoubleTapToSleepHook.onHook(HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))
        val manager = FakeStatusBarKeyguardViewManager()
        fun chainWithArgs(args: List<Any?>): io.github.libxposed.api.XposedInterface.Chain {
            val chain = mock(io.github.libxposed.api.XposedInterface.Chain::class.java)
            whenever(chain.thisObject).thenReturn(manager)
            whenever(chain.args).thenReturn(args)
            return chain
        }

        hookers.getValue("showPrimaryBouncer").intercept(chainWithArgs(listOf(true)))
        assertTrue(DoubleTapToSleepHook.isBouncerShowingForTest)

        hookers.getValue("reset").intercept(chainWithArgs(listOf(false)))
        assertTrue(DoubleTapToSleepHook.isBouncerShowingForTest)

        hookers.getValue("reset").intercept(chainWithArgs(listOf(true)))
        assertFalse(DoubleTapToSleepHook.isBouncerShowingForTest)

        hookers.getValue("showPrimaryBouncer").intercept(chainWithArgs(listOf(true)))
        assertTrue(DoubleTapToSleepHook.isBouncerShowingForTest)
        hookers.getValue("hidePrimaryBouncer").intercept(chainWithArgs(listOf(false)))
        assertFalse(DoubleTapToSleepHook.isBouncerShowingForTest)

        hookers.getValue("showPrimaryBouncer").intercept(chainWithArgs(listOf(true)))
        assertTrue(DoubleTapToSleepHook.isBouncerShowingForTest)
        hookers.getValue("hide").intercept(chainWithArgs(listOf(0L, 100L)))
        assertFalse(DoubleTapToSleepHook.isBouncerShowingForTest)
    }
}
