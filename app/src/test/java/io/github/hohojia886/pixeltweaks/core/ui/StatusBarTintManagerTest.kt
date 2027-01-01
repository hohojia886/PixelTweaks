package io.github.hohojia886.pixeltweaks.core.ui

import android.graphics.Color
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.reflect.Method
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatusBarTintManagerTest {

    private lateinit var module: XposedModule
    private lateinit var hookers: MutableMap<String, XposedInterface.Hooker>

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        StatusBarTintManager.resetForTest()
        hookers = mutableMapOf()
        module = mock(XposedModule::class.java)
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
    }

    @Suppress("unused")
    private interface FakeDarkIconDispatcher {
        fun applyDark(areas: Any?, darkIntensity: Float, tint: Int)
    }

    @Suppress("unused")
    private class FakeDarkIconDispatcherImpl {
        fun applyDark(areas: Any?, darkIntensity: Float, tint: Int) {}
    }

    @Suppress("unused")
    private class FakeClock {
        fun setTextColor(color: Int) {}
    }

    @Test
    fun testEmptyClassLoaderDoesNotLatchIsHookedAndLaterRealClassLoaderInstallsHooks() {
        val missingLoader = mock(ClassLoader::class.java)
        whenever(missingLoader.loadClass(any())).thenThrow(ClassNotFoundException("missing"))

        StatusBarTintManager.register(module, missingLoader) {}
        assertFalse(StatusBarTintManager.isHookedForTest)

        val realLoader = mock(ClassLoader::class.java)
        whenever(realLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.statusbar.policy.Clock") {
                FakeClock::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        StatusBarTintManager.register(module, realLoader) {}
        assertTrue(StatusBarTintManager.isHookedForTest)
        assertTrue(hookers.containsKey("setTextColor"))
    }

    @Test
    fun testAbstractDispatcherDoesNotLatchWhileConcreteImplHooksAndNotifiesObservers() {
        val interfaceOnlyLoader = mock(ClassLoader::class.java)
        whenever(interfaceOnlyLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.plugins.DarkIconDispatcher") {
                FakeDarkIconDispatcher::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        StatusBarTintManager.register(module, interfaceOnlyLoader) {}
        assertFalse(StatusBarTintManager.isHookedForTest)

        val concreteLoader = mock(ClassLoader::class.java)
        whenever(concreteLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl") {
                FakeDarkIconDispatcherImpl::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        val observed = mutableListOf<Int>()
        StatusBarTintManager.register(module, concreteLoader) { observed.add(it) }
        ShadowLooper.runUiThreadTasks()
        assertTrue(StatusBarTintManager.isHookedForTest)

        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.args).thenReturn(listOf(null, 1f, Color.BLACK))
        hookers.getValue("applyDark").intercept(chain)
        ShadowLooper.runUiThreadTasks()

        assertEquals(Color.BLACK, StatusBarTintManager.currentTint)
        assertTrue(observed.contains(Color.BLACK))
        verify(chain).proceed()
    }

    @Test
    fun testThrowingInitialObserverDoesNotCrashMainLooper() {
        val missingLoader = mock(ClassLoader::class.java)
        whenever(missingLoader.loadClass(any())).thenThrow(ClassNotFoundException("missing"))

        StatusBarTintManager.register(module, missingLoader) {
            throw IllegalStateException("observer boom")
        }
        ShadowLooper.runUiThreadTasks()
        assertFalse(StatusBarTintManager.isHookedForTest)
    }

    @Test
    fun testTrippedHealthGuardBypassesHookBodyWhileProceeding() {
        val concreteLoader = mock(ClassLoader::class.java)
        whenever(concreteLoader.loadClass(any())).thenAnswer { inv ->
            if (inv.arguments[0] == "com.android.systemui.statusbar.phone.DarkIconDispatcherImpl") {
                FakeDarkIconDispatcherImpl::class.java
            } else {
                throw ClassNotFoundException(inv.arguments[0].toString())
            }
        }

        StatusBarTintManager.register(module, concreteLoader) {}
        FeatureHealthGuard.handleFor("StatusBarTintManager")
            .tripImmediately(RuntimeException("simulated failure"), "unit test")

        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.args).thenReturn(listOf(null, 1f, Color.RED))
        hookers.getValue("applyDark").intercept(chain)
        ShadowLooper.runUiThreadTasks()

        assertEquals(Color.WHITE, StatusBarTintManager.currentTint)
        verify(chain).proceed()
    }
}
