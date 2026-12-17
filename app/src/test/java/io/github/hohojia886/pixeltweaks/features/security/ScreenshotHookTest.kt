package io.github.hohojia886.pixeltweaks.features.security

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.view.WindowManager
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
import java.lang.reflect.Executable
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenshotHookTest {

    private class FakeSurfaceControlBuilder {
        @Suppress("unused")
        fun setSecure(secure: Boolean): Any = this
    }

    private class FakeScreenCaptureObserver {
        @Suppress("unused")
        fun onScreenCaptured() {}
    }

    private class FakeWindowManagerImpl {
        @Suppress("unused")
        fun addScreenRecordingCallback(executor: Any?, callback: Any?): Int = 1
    }

    private class FakeScreenRecordingCallbacks {
        @Suppress("unused")
        fun notifyCallbacks(state: Int) {}
    }

    private class FakeWindowManagerService {
        @Suppress("unused")
        fun addWindow(attrs: WindowManager.LayoutParams) {}

        @Suppress("unused")
        fun relayoutWindow(attrs: WindowManager.LayoutParams) {}

        @Suppress("unused")
        fun notifyScreenshotListeners(displayId: Int): List<Any> = listOf("listener")

        @Suppress("unused")
        fun registerScreenRecordingCallback(callback: Any?): Boolean = true
    }

    private class FakeActivityTaskManagerService {
        @Suppress("unused")
        fun notifyScreenshotListeners(displayId: Int): List<Any> = listOf("atms-listener")
    }

    private class FakeWindowState {
        @Suppress("unused")
        fun isSecureLocked(): Boolean = true
    }

    private class FakeScreenRecordingCallbackController {
        @Suppress("unused")
        fun register(callback: Any?): Boolean = true

        @Suppress("unused")
        fun dispatchCallbacks(callbacks: Any?, visible: Boolean) {}
    }

    private class FakeServiceManager {
        companion object {
            @JvmStatic
            @Suppress("unused")
            fun getService(@Suppress("UNUSED_PARAMETER") name: String): Any? = null
        }
    }

    private class FakeFrameworkClassLoader(parent: ClassLoader) : ClassLoader(parent) {
        private val overrides = mapOf(
            "android.os.ServiceManager" to FakeServiceManager::class.java,
            "android.view.SurfaceControl\$Builder" to FakeSurfaceControlBuilder::class.java,
            "android.app.ScreenCaptureCallbackHandler\$ScreenCaptureObserver" to FakeScreenCaptureObserver::class.java,
            "android.view.WindowManagerImpl" to FakeWindowManagerImpl::class.java,
            "android.view.ScreenRecordingCallbacks" to FakeScreenRecordingCallbacks::class.java,
            "com.android.server.wm.WindowManagerService" to FakeWindowManagerService::class.java,
            "com.android.server.wm.ActivityTaskManagerService" to FakeActivityTaskManagerService::class.java,
            "com.android.server.wm.WindowState" to FakeWindowState::class.java,
            "com.android.server.wm.ScreenRecordingCallbackController" to FakeScreenRecordingCallbackController::class.java,
        )

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            return overrides[name] ?: super.loadClass(name, resolve)
        }
    }

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        FeatureHealthGuard.resetForTest()
        ScreenshotHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @After
    fun tearDown() {
        ScreenshotHook.resetForTest()
        FeatureHealthGuard.resetForTest()
    }

    @Test
    fun testInitialLoadAndReactiveToggleUpdates() {
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, false)
        ScreenshotServerFeature.onHook(HookContext(module, javaClass.classLoader!!, "android", isSystemServer = true))
        assertFalse(ScreenshotHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertTrue(ScreenshotHook.isEnabled)
    }

    @Test
    fun testScreenshotAndRecordingDecisionHelpers() {
        ScreenshotHook.isEnabled = true
        assertTrue(ScreenshotHook.shouldSuppressScreenshotNotification())
        assertEquals(ScreenshotHook.SCREEN_RECORDING_STATE_NOT_VISIBLE, ScreenshotHook.resolveScreenRecordingInitialState(1))
        assertEquals(ScreenshotHook.SCREEN_RECORDING_STATE_NOT_VISIBLE, ScreenshotHook.resolveScreenRecordingInitialState(0))
        assertFalse(ScreenshotHook.resolveScreenRecordingInitialState(true))
        assertFalse(ScreenshotHook.resolveScreenRecordingInitialState(false))
        assertTrue(ScreenshotHook.shouldSuppressScreenRecordingDispatch(listOf(Any(), true)))
        assertTrue(ScreenshotHook.shouldSuppressScreenRecordingDispatch(listOf(Any())))
        assertFalse(ScreenshotHook.shouldSuppressScreenRecordingDispatch(listOf(Any(), false)))
        assertTrue(ScreenshotHook.shouldSuppressScreenRecordingStateCallback(listOf(1)))
        assertFalse(ScreenshotHook.shouldSuppressScreenRecordingStateCallback(listOf(0)))

        ScreenshotHook.isEnabled = false
        assertFalse(ScreenshotHook.shouldSuppressScreenshotNotification())
        assertEquals(1, ScreenshotHook.resolveScreenRecordingInitialState(1))
        assertTrue(ScreenshotHook.resolveScreenRecordingInitialState(true))
        assertFalse(ScreenshotHook.shouldSuppressScreenRecordingDispatch(listOf(Any(), true)))
        assertFalse(ScreenshotHook.shouldSuppressScreenRecordingStateCallback(listOf(1)))
    }

    @Test
    fun testHookAppSuppressesDeliveriesAndPreservesRegistrationLifecycle() {
        val capturedHooks = installHookCapturer()
        val fakeLoader = FakeFrameworkClassLoader(javaClass.classLoader!!)

        ModuleSettings.putForTest(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, true)
        ScreenshotAppFeature.onHook(
            HookContext(module, fakeLoader, "com.example.banking", isSystemServer = false)
        )

        val setSecureHooker = capturedHooks["${FakeSurfaceControlBuilder::class.java.name}#setSecure"]!!
        val screenCaptureObserverHooker = capturedHooks["${FakeScreenCaptureObserver::class.java.name}#onScreenCaptured"]!!
        val wmAddRecordingHooker = capturedHooks["${FakeWindowManagerImpl::class.java.name}#addScreenRecordingCallback"]!!
        val notifyCallbacksHooker = capturedHooks["${FakeScreenRecordingCallbacks::class.java.name}#notifyCallbacks"]!!

        // SurfaceControl.Builder#setSecure forces false via proceed(arrayOf(false)) when enabled.
        var unsecureProceedArgs: Array<Any?>? = null
        var defaultProceedCount = 0
        val secureChain = fakeChain(mutableListOf<Any?>(true)) { defaultProceedCount++; "builder" }
        whenever(secureChain.proceed(any<Array<Any?>>())).thenAnswer { inv ->
            unsecureProceedArgs = inv.getArgument(0)
            "builder-unsecure"
        }
        assertEquals("builder-unsecure", setSecureHooker.intercept(secureChain))
        assertEquals(0, defaultProceedCount)
        assertEquals(listOf<Any?>(false), unsecureProceedArgs?.toList())

        // ScreenCaptureObserver#onScreenCaptured is suppressed cleanly when enabled.
        var observerProceedCount = 0
        val observerChain = fakeChain(mutableListOf<Any?>()) { observerProceedCount++; null }
        assertNull(screenCaptureObserverHooker.intercept(observerChain))
        assertEquals(0, observerProceedCount)

        // WindowManagerImpl#addScreenRecordingCallback ALWAYS calls proceed() so unregistration won't crash.
        var addRecordingProceedCount = 0
        val addRecordingChain = fakeChain(mutableListOf<Any?>()) { addRecordingProceedCount++; 1 }
        assertEquals(ScreenshotHook.SCREEN_RECORDING_STATE_NOT_VISIBLE, wmAddRecordingHooker.intercept(addRecordingChain))
        assertEquals(1, addRecordingProceedCount)

        // ScreenRecordingCallbacks#notifyCallbacks suppresses VISIBLE (1) but allows NOT_VISIBLE (0).
        var notifyProceedCount = 0
        assertNull(notifyCallbacksHooker.intercept(fakeChain(mutableListOf<Any?>(1)) { notifyProceedCount++; null }))
        assertEquals(0, notifyProceedCount)
        notifyCallbacksHooker.intercept(fakeChain(mutableListOf<Any?>(0)) { notifyProceedCount++; null })
        assertEquals(1, notifyProceedCount)

        // Turning toggle OFF immediately restores native delivery & original recording states.
        ScreenshotHook.isEnabled = false
        assertEquals("builder", setSecureHooker.intercept(secureChain))
        assertEquals(1, defaultProceedCount)

        screenCaptureObserverHooker.intercept(observerChain)
        assertEquals(1, observerProceedCount)

        assertEquals(1, wmAddRecordingHooker.intercept(addRecordingChain))
        assertEquals(2, addRecordingProceedCount)

        notifyCallbacksHooker.intercept(fakeChain(mutableListOf<Any?>(1)) { notifyProceedCount++; null })
        assertEquals(2, notifyProceedCount)
    }

    @Test
    fun testHookSystemServerSuppressesCaptureListenersAndMasksScreenRecordingCallbacks() {
        val capturedHooks = installHookCapturer()
        val fakeLoader = FakeFrameworkClassLoader(javaClass.classLoader!!)

        ModuleSettings.putForTest(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, true)
        ScreenshotServerFeature.onHook(
            HookContext(module, fakeLoader, "android", isSystemServer = true)
        )

        val addWindowHooker = capturedHooks["${FakeWindowManagerService::class.java.name}#addWindow"]!!
        val wmsRegisterHooker = capturedHooks["${FakeWindowManagerService::class.java.name}#registerScreenRecordingCallback"]!!
        val wmsNotifyHooker = capturedHooks["${FakeWindowManagerService::class.java.name}#notifyScreenshotListeners"]!!
        val atmsNotifyHooker = capturedHooks["${FakeActivityTaskManagerService::class.java.name}#notifyScreenshotListeners"]!!
        val isSecureLockedHooker = capturedHooks["${FakeWindowState::class.java.name}#isSecureLocked"]!!
        val ctrlRegisterHooker = capturedHooks["${FakeScreenRecordingCallbackController::class.java.name}#register"]!!
        val ctrlDispatchHooker = capturedHooks["${FakeScreenRecordingCallbackController::class.java.name}#dispatchCallbacks"]!!

        // addWindow strips FLAG_SECURE before proceed().
        val attrs = WindowManager.LayoutParams().apply { flags = WindowManager.LayoutParams.FLAG_SECURE or 0x10 }
        var addWindowProceeds = 0
        addWindowHooker.intercept(fakeChain(mutableListOf<Any?>(attrs)) { addWindowProceeds++; null })
        assertEquals(1, addWindowProceeds)
        assertEquals(0, attrs.flags and WindowManager.LayoutParams.FLAG_SECURE)

        // WindowState#isSecureLocked short-circuits to false when enabled.
        var isSecureProceeds = 0
        val isSecureChain = fakeChain(mutableListOf<Any?>()) { isSecureProceeds++; true }
        assertEquals(false, isSecureLockedHooker.intercept(isSecureChain))
        assertEquals(0, isSecureProceeds)

        // WMS & ATMS notifyScreenshotListeners return emptyList() without proceeding when enabled.
        var wmsNotifyProceeds = 0
        val wmsNotifyChain = fakeChain(mutableListOf<Any?>(0)) { wmsNotifyProceeds++; listOf("listener") }
        assertEquals(emptyList<Any>(), wmsNotifyHooker.intercept(wmsNotifyChain))
        assertEquals(0, wmsNotifyProceeds)

        var atmsNotifyProceeds = 0
        val atmsNotifyChain = fakeChain(mutableListOf<Any?>(0)) { atmsNotifyProceeds++; listOf("atms") }
        assertEquals(emptyList<Any>(), atmsNotifyHooker.intercept(atmsNotifyChain))
        assertEquals(0, atmsNotifyProceeds)

        // Controller#register & WMS#registerScreenRecordingCallback ALWAYS invoke proceed() and mask true -> false.
        var ctrlRegisterProceeds = 0
        val ctrlRegisterChain = fakeChain(mutableListOf<Any?>(Any())) { ctrlRegisterProceeds++; true }
        assertEquals(false, ctrlRegisterHooker.intercept(ctrlRegisterChain))
        assertEquals(1, ctrlRegisterProceeds)

        var wmsRegisterProceeds = 0
        val wmsRegisterChain = fakeChain(mutableListOf<Any?>(Any())) { wmsRegisterProceeds++; true }
        assertEquals(false, wmsRegisterHooker.intercept(wmsRegisterChain))
        assertEquals(1, wmsRegisterProceeds)

        // Controller#dispatchCallbacks suppresses visible=true while letting visible=false pass.
        var dispatchProceeds = 0
        assertNull(ctrlDispatchHooker.intercept(fakeChain(mutableListOf<Any?>(Any(), true)) { dispatchProceeds++; null }))
        assertEquals(0, dispatchProceeds)
        ctrlDispatchHooker.intercept(fakeChain(mutableListOf<Any?>(Any(), false)) { dispatchProceeds++; null })
        assertEquals(1, dispatchProceeds)

        // Disabling Unrestricted Screenshots immediately restores original system_server behavior.
        ScreenshotHook.isEnabled = false
        assertEquals(true, isSecureLockedHooker.intercept(isSecureChain))
        assertEquals(1, isSecureProceeds)
        assertEquals(listOf("listener"), wmsNotifyHooker.intercept(wmsNotifyChain))
        assertEquals(1, wmsNotifyProceeds)
        assertEquals(listOf("atms"), atmsNotifyHooker.intercept(atmsNotifyChain))
        assertEquals(1, atmsNotifyProceeds)
        assertEquals(true, ctrlRegisterHooker.intercept(ctrlRegisterChain))
        assertEquals(2, ctrlRegisterProceeds)
        assertEquals(true, wmsRegisterHooker.intercept(wmsRegisterChain))
        assertEquals(2, wmsRegisterProceeds)
        ctrlDispatchHooker.intercept(fakeChain(mutableListOf<Any?>(Any(), true)) { dispatchProceeds++; null })
        assertEquals(2, dispatchProceeds)
    }

    private fun installHookCapturer(): MutableMap<String, XposedInterface.Hooker> {
        val capturedHooks = mutableMapOf<String, XposedInterface.Hooker>()
        val handle = mock(XposedInterface.HookHandle::class.java)
        whenever(module.hook(any())).thenAnswer { invocation ->
            val executable = invocation.getArgument<Executable>(0)
            val key = "${executable.declaringClass.name}#${executable.name}"
            val builder = mock(XposedInterface.HookBuilder::class.java)
            whenever(builder.intercept(any())).thenAnswer { hookInv ->
                capturedHooks[key] = hookInv.getArgument(0)
                handle
            }
            builder
        }
        return capturedHooks
    }

    private fun fakeChain(argsList: MutableList<Any?>, proceedBlock: () -> Any?): XposedInterface.Chain {
        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.args).thenReturn(argsList)
        whenever(chain.proceed()).thenAnswer { proceedBlock() }
        return chain
    }
}
