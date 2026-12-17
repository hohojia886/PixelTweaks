@file:Suppress("DEPRECATION")

package io.github.hohojia886.pixeltweaks.core.xposed

import android.content.Intent
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Reflection, hook DSL, and Intent extra parsing helpers for libxposed API 102.
 */

/**
 * Intercepts [method] to execute [block] strictly BEFORE the original implementation runs.
 *
 * @param method Target [Executable] (method or constructor) to hook.
 * @param block Callback receiving the active [XposedInterface.Chain].
 * @return Handle representing the registered hook.
 */
inline fun XposedModule.hookBefore(
    method: Executable,
    crossinline block: (XposedInterface.Chain) -> Unit,
): XposedInterface.HookHandle {
    return this.hook(method).intercept { chain ->
        block(chain)
        chain.proceed()
    }
}

/**
 * Intercepts [method] to execute [block] strictly AFTER the original implementation completes.
 *
 * @param method Target [Executable] (method or constructor) to hook.
 * @param block Callback receiving the active [XposedInterface.Chain] and original return value.
 * @return Handle representing the registered hook.
 */
inline fun XposedModule.hookAfter(
    method: Executable,
    crossinline block: (chain: XposedInterface.Chain, result: Any?) -> Unit,
): XposedInterface.HookHandle {
    return this.hook(method).intercept { chain ->
        val res = chain.proceed()
        block(chain, res)
        res
    }
}

/**
 * Attempts to deoptimize a caller [executable] so AOT-compiled methods cannot inline hooked callees.
 * Wraps framework `deoptimize` calls cleanly and logs failures instead of throwing.
 *
 * @param executable Caller [Executable] (such as `handleBindApplication` or `Application` subclass `onCreate`).
 * @param logTag Logger category tag for diagnostics.
 * @return True if deoptimization succeeded; false otherwise.
 */
fun XposedModule.safeDeoptimize(executable: Executable, logTag: String = "Runtime"): Boolean {
    return runCatching {
        deoptimize(executable)
    }.onFailure { e ->
        Logger.d(logTag, "Probe", "Failed to deoptimize ${executable.declaringClass.simpleName}#${executable.name}: ${e.message}")
    }.getOrDefault(false)
}

/**
 * Extracts an integer extra flexibly from Int, generic Number, or String encodings.
 *
 * @param name Intent extra key.
 * @param defaultValue Value returned when extra is absent or unparseable.
 * @return Parsed integer value or [defaultValue].
 */
fun Intent.getFlexibleIntExtra(name: String, defaultValue: Int): Int {
    if (!hasExtra(name)) return defaultValue
    val extras = extras ?: return defaultValue
    val value = extras[name] ?: return defaultValue
    return when (value) {
        is Int -> value
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: defaultValue
        else -> defaultValue
    }
}

/**
 * Extracts a float extra flexibly from Float, generic Number, or String encodings.
 *
 * @param name Intent extra key.
 * @param defaultValue Value returned when extra is absent or unparseable.
 * @return Parsed float value or [defaultValue].
 */
fun Intent.getFlexibleFloatExtra(name: String, defaultValue: Float): Float {
    if (!hasExtra(name)) return defaultValue
    val extras = extras ?: return defaultValue
    val value = extras[name] ?: return defaultValue
    return when (value) {
        is Float -> value
        is Number -> value.toFloat()
        is String -> value.toFloatOrNull() ?: defaultValue
        else -> defaultValue
    }
}

/**
 * Extracts a long extra flexibly from Long, generic Number, or String encodings.
 *
 * @param name Intent extra key.
 * @param defaultValue Value returned when extra is absent or unparseable.
 * @return Parsed long value or [defaultValue].
 */
fun Intent.getFlexibleLongExtra(name: String, defaultValue: Long): Long {
    if (!hasExtra(name)) return defaultValue
    val extras = extras ?: return defaultValue
    val value = extras[name] ?: return defaultValue
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: defaultValue
        else -> defaultValue
    }
}

/**
 * Reflectively locates a declared field by walking up the inheritance hierarchy of [clazz].
 *
 * @param clazz Starting class to inspect.
 * @param name Exact declared field name.
 * @return Accessible [Field] if found; null otherwise.
 */
fun findField(clazz: Class<*>, name: String): Field? {
    var current: Class<*>? = clazz
    while (current != null) {
        try {
            return current.getDeclaredField(name).apply { isAccessible = true }
        } catch (_: NoSuchFieldException) {
            current = current.superclass
        }
    }
    return null
}

/**
 * Reflectively locates a declared method by walking up the inheritance hierarchy of [clazz].
 *
 * @param clazz Starting class to inspect.
 * @param name Exact declared method name.
 * @param parameterTypes Optional ordered parameter types for overload resolution.
 * @return Accessible [Method] if found; null otherwise.
 */
fun findMethod(clazz: Class<*>, name: String, vararg parameterTypes: Class<*>): Method? {
    var current: Class<*>? = clazz
    while (current != null) {
        try {
            return current.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
        } catch (_: NoSuchMethodException) {
            current = current.superclass
        }
    }
    return null
}
