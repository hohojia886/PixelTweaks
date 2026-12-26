package io.github.hohojia886.pixeltweaks.core.xposed

import android.content.Intent
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HookExtensionsTest {

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
    }

    @Test
    fun testGetFlexibleIntExtraHandlesMultipleEncodings() {
        assertEquals(5, Intent().apply { putExtra("key", 5) }.getFlexibleIntExtra("key", 1))
        assertEquals(8, Intent().apply { putExtra("key", 8.0f) }.getFlexibleIntExtra("key", 1))
        assertEquals(12, Intent().apply { putExtra("key", "12") }.getFlexibleIntExtra("key", 1))
        assertEquals(1, Intent().getFlexibleIntExtra("missing", 1))
    }

    @Test
    fun testGetFlexibleFloatExtraHandlesMultipleEncodings() {
        assertEquals(2.5f, Intent().apply { putExtra("key", 2.5f) }.getFlexibleFloatExtra("key", 1.0f))
        assertEquals(4.0f, Intent().apply { putExtra("key", 4) }.getFlexibleFloatExtra("key", 1.0f))
        assertEquals(3.14f, Intent().apply { putExtra("key", "3.14") }.getFlexibleFloatExtra("key", 1.0f))
        assertEquals(1.0f, Intent().getFlexibleFloatExtra("missing", 1.0f))
    }

    @Test
    fun testGetFlexibleLongExtraHandlesMultipleEncodings() {
        assertEquals(999L, Intent().apply { putExtra("key", 999L) }.getFlexibleLongExtra("key", 0L))
        assertEquals(42L, Intent().apply { putExtra("key", 42) }.getFlexibleLongExtra("key", 0L))
        assertEquals(12345L, Intent().apply { putExtra("key", "12345") }.getFlexibleLongExtra("key", 0L))
        assertEquals(7L, Intent().getFlexibleLongExtra("missing", 7L))
    }

    @Suppress("unused")
    private open class ReflectionBase {
        private val baseField: String = "base"
        private fun baseMethod(input: Int): Int = input * 2
    }

    @Suppress("unused")
    private class ReflectionChild : ReflectionBase() {
        private val childField: Int = 42
    }

    @Test
    fun testFindFieldAndFindMethodTraverseSuperclassHierarchy() {
        val instance = ReflectionChild()
        assertEquals(42, findField(ReflectionChild::class.java, "childField")?.get(instance))
        assertEquals("base", findField(ReflectionChild::class.java, "baseField")?.get(instance))
        assertEquals(null, findField(ReflectionChild::class.java, "doesNotExist"))

        val baseMethod = findMethod(ReflectionChild::class.java, "baseMethod", Int::class.javaPrimitiveType!!)
        assertEquals(14, baseMethod?.invoke(instance, 7))
        assertEquals(null, findMethod(ReflectionChild::class.java, "missingMethod"))
    }

    private fun captureHookInterceptor(
        health: FeatureCircuitHandle,
        transform: (XposedInterface.Chain, Any?) -> Any?,
    ): XposedInterface.Hooker {
        val module = mock(XposedModule::class.java)
        val builder = mock(XposedInterface.HookBuilder::class.java)
        val handle = mock(XposedInterface.HookHandle::class.java)
        val method = ReflectionBase::class.java.getDeclaredMethod("baseMethod", Int::class.javaPrimitiveType!!)
        whenever(module.hook(method)).thenReturn(builder)
        whenever(builder.intercept(any())).thenReturn(handle)

        module.hookAfterTransformGuarded(method, health, transform)
        val captor = ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        verify(builder).intercept(captor.capture())
        return captor.value
    }

    @Test
    fun testHookAfterTransformGuardedTransformsAndSkipsWhenTripped() {
        val health = FeatureHealthGuard.handleFor("TransformOk", failureThreshold = 2)
        val hooker = captureHookInterceptor(health) { _, result -> "${result}-mod" }

        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.proceed()).thenReturn("orig")

        assertEquals("orig-mod", hooker.intercept(chain))
        assertEquals(0, health.snapshot().consecutiveFailures)

        health.tripImmediately(IllegalStateException("trip"))
        assertTrue(health.isTripped)
        assertEquals("orig", hooker.intercept(chain))
    }

    @Test
    fun testHookAfterTransformGuardedHandlesModuleFailureAndPropagatesFrameworkErrors() {
        val health = FeatureHealthGuard.handleFor("TransformFail", failureThreshold = 2)
        val failingHooker = captureHookInterceptor(health) { _, _ ->
            throw IllegalStateException("module bug")
        }

        val normalChain = mock(XposedInterface.Chain::class.java)
        whenever(normalChain.proceed()).thenReturn("orig")
        assertEquals("orig", failingHooker.intercept(normalChain))
        assertEquals(1, health.snapshot().consecutiveFailures)

        val proceedErrorChain = mock(XposedInterface.Chain::class.java)
        whenever(proceedErrorChain.proceed()).thenThrow(IllegalArgumentException("framework error"))
        assertFailsWith<IllegalArgumentException> {
            failingHooker.intercept(proceedErrorChain)
        }
        assertEquals(1, health.snapshot().consecutiveFailures)

        val vmErrorHealth = FeatureHealthGuard.handleFor("TransformVmError", failureThreshold = 2)
        val vmErrorHooker = captureHookInterceptor(vmErrorHealth) { _, _ ->
            throw OutOfMemoryError("fatal vm error")
        }
        assertFailsWith<OutOfMemoryError> {
            vmErrorHooker.intercept(normalChain)
        }
        assertEquals(0, vmErrorHealth.snapshot().consecutiveFailures)
    }
}
