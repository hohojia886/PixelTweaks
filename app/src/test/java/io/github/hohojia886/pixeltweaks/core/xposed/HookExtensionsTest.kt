package io.github.hohojia886.pixeltweaks.core.xposed

import android.content.Intent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HookExtensionsTest {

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
}
