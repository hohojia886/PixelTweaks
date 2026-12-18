package io.github.hohojia886.pixeltweaks.core.logging

import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Standardized logging utility for the PixelTweaks module.
 *
 * Prepends the mandatory `PXTK_` tag prefix, formats payloads as `[Status] Message`,
 * routes logs through category filters (`logSecurity`, `logInterface`, `logGestures`, `logQuickSettings`),
 * and ensures critical `Hook` and `Runtime` errors are never suppressed before settings sync.
 */
object Logger {

    /**
     * Abstraction over the logging backend (Android Logcat by default, replaceable in tests).
     */
    interface Logger {
        /** Logs a verbose level message. */
        fun v(tag: String, msg: String)

        /** Logs a debug level message. */
        fun d(tag: String, msg: String)

        /** Logs an info level message. */
        fun i(tag: String, msg: String)

        /** Logs a warning level message. */
        fun w(tag: String, msg: String)

        /** Logs an error level message with an optional [Throwable]. */
        fun e(tag: String, msg: String, tr: Throwable?)
    }

    private object AndroidLogger : Logger {
        override fun v(tag: String, msg: String) { Log.v(tag, msg) }
        override fun d(tag: String, msg: String) { Log.d(tag, msg) }
        override fun i(tag: String, msg: String) { Log.i(tag, msg) }
        override fun w(tag: String, msg: String) { Log.w(tag, msg) }
        override fun e(tag: String, msg: String, tr: Throwable?) { Log.e(tag, msg, tr) }
    }

    @Volatile var logger: Logger = AndroidLogger

    @Volatile var isMasterEnabled = false
    @Volatile var logSecurity = true
    @Volatile var logInterface = true
    @Volatile var logGestures = true
    @Volatile var logQuickSettings = true

    private val LOG_SETTING_KEYS = setOf(
        PreferenceKeys.ENABLE_MASTER_LOG,
        PreferenceKeys.LOG_SECURITY,
        PreferenceKeys.LOG_INTERFACE,
        PreferenceKeys.LOG_GESTURES,
        PreferenceKeys.LOG_QUICK_SETTINGS,
    )

    private val attachedToSettings = AtomicBoolean(false)
    @Volatile private var lastBroadcastKey = ""
    @Volatile private var lastBroadcastTime = 0L

    /**
     * Binds [Logger] directly to [settings] so log switches initialize immediately
     * and update reactively on any RemotePreferences, DE reconciliation, or Broadcast change.
     *
     * @param settings Process-wide [ModuleSettings] store.
     */
    fun attachToSettings(settings: ModuleSettings) {
        applySnapshot(settings)
        if (attachedToSettings.compareAndSet(false, true)) {
            settings.observe(LOG_SETTING_KEYS) { event ->
                val changedMaster = PreferenceKeys.ENABLE_MASTER_LOG in event.changedKeys
                applySnapshot(settings)
                val key = if (event.isFullSync) "ALL_SETTINGS" else event.changedKeys.firstOrNull { it in LOG_SETTING_KEYS } ?: return@observe
                val value = when (key) {
                    PreferenceKeys.ENABLE_MASTER_LOG, "ALL_SETTINGS" -> isMasterEnabled
                    PreferenceKeys.LOG_SECURITY -> logSecurity
                    PreferenceKeys.LOG_INTERFACE -> logInterface
                    PreferenceKeys.LOG_GESTURES -> logGestures
                    PreferenceKeys.LOG_QUICK_SETTINGS -> logQuickSettings
                    else -> isMasterEnabled
                }
                if (isMasterEnabled || changedMaster) {
                    logToggleDebounced(key, value)
                }
            }
        }
    }

    /**
     * Applies current logging flag values from [settings] immediately without attaching another listener.
     *
     * @param settings Process-wide [ModuleSettings] store.
     */
    fun applySnapshot(settings: ModuleSettings) {
        val wasMaster = isMasterEnabled
        isMasterEnabled = settings.getBoolean(PreferenceKeys.ENABLE_MASTER_LOG)
        logSecurity = settings.getBoolean(PreferenceKeys.LOG_SECURITY)
        logInterface = settings.getBoolean(PreferenceKeys.LOG_INTERFACE)
        logGestures = settings.getBoolean(PreferenceKeys.LOG_GESTURES)
        logQuickSettings = settings.getBoolean(PreferenceKeys.LOG_QUICK_SETTINGS)

        if (isMasterEnabled && !wasMaster) {
            logger.i("PXTK_Hook", "[Sync] Logger synced (Master=$isMasterEnabled, PID=${Process.myPid()})")
        }
    }

    /**
     * Handles real-time log toggle updates received directly via IPC broadcast intents.
     *
     * @param intent Incoming [IpcContract.ACTION_SETTINGS_SYNC] or [IpcContract.ACTION_SETTING_CHANGED] intent.
     */
    fun handleBroadcast(intent: Intent) {
        val action = intent.action ?: return

        var isChanged = false
        var targetKey = ""
        var targetValue = false

        if (action == IpcContract.ACTION_SETTINGS_SYNC) {
            isMasterEnabled = intent.getBooleanExtra(PreferenceKeys.ENABLE_MASTER_LOG, false)
            logSecurity = intent.getBooleanExtra(PreferenceKeys.LOG_SECURITY, true)
            logInterface = intent.getBooleanExtra(PreferenceKeys.LOG_INTERFACE, true)
            logGestures = intent.getBooleanExtra(PreferenceKeys.LOG_GESTURES, true)
            logQuickSettings = intent.getBooleanExtra(PreferenceKeys.LOG_QUICK_SETTINGS, true)
            isChanged = true
            targetKey = "ALL_SETTINGS"
            targetValue = isMasterEnabled
        } else if (action == IpcContract.ACTION_SETTING_CHANGED) {
            val key = intent.getStringExtra(PreferenceKeys.EXTRA_KEY) ?: return
            val value = intent.getBooleanExtra(PreferenceKeys.EXTRA_VALUE, true)
            when (key) {
                PreferenceKeys.ENABLE_MASTER_LOG -> if (isMasterEnabled != value) { isMasterEnabled = value; isChanged = true }
                PreferenceKeys.LOG_SECURITY -> if (logSecurity != value) { logSecurity = value; isChanged = true }
                PreferenceKeys.LOG_INTERFACE -> if (logInterface != value) { logInterface = value; isChanged = true }
                PreferenceKeys.LOG_GESTURES -> if (logGestures != value) { logGestures = value; isChanged = true }
                PreferenceKeys.LOG_QUICK_SETTINGS -> if (logQuickSettings != value) { logQuickSettings = value; isChanged = true }
            }
            targetKey = key
            targetValue = value
        }

        if (isChanged && (isMasterEnabled || targetKey == PreferenceKeys.ENABLE_MASTER_LOG)) {
            logToggleDebounced(targetKey, targetValue)
        }
    }

    private fun logToggleDebounced(targetKey: String, targetValue: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (targetKey != lastBroadcastKey || now - lastBroadcastTime > 2000L) {
            lastBroadcastKey = targetKey
            lastBroadcastTime = now
            logger.i("PXTK_Hook", "[Success] Log setting [$targetKey] updated to $targetValue")
        }
    }

    /** Returns true if logs for [tag] are active under current master and category switches. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun isLoggable(tag: String): Boolean = isMasterEnabled && isSubEnabled(tag)

    /** Logs a debug message if master and category toggles are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun d(tag: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.d("PXTK_$tag", msg) }
        }
    }

    /** Logs a lazily formatted debug message only when master and category toggles are enabled. */
    inline fun d(tag: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.d("PXTK_$tag", msg()) }
        }
    }

    /** Logs a debug message with a bracketed `[status]` prefix if master and sub-toggle are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun d(tag: String, status: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.d("PXTK_$tag", "[$status] $msg") }
        }
    }

    /** Logs a lazily formatted debug message with `[status]` prefix only when enabled. */
    inline fun d(tag: String, status: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.d("PXTK_$tag", "[$status] ${msg()}") }
        }
    }

    /** Logs an info message if master and category toggles are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun i(tag: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.i("PXTK_$tag", msg) }
        }
    }

    /** Logs a lazily formatted info message only when master and category toggles are enabled. */
    inline fun i(tag: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.i("PXTK_$tag", msg()) }
        }
    }

    /** Logs an info message with a bracketed `[status]` prefix if master and sub-toggle are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun i(tag: String, status: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.i("PXTK_$tag", "[$status] $msg") }
        }
    }

    /** Logs a lazily formatted info message with `[status]` prefix only when enabled. */
    inline fun i(tag: String, status: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.i("PXTK_$tag", "[$status] ${msg()}") }
        }
    }

    /**
     * Logs an error message with an optional [Throwable].
     * Critical `"Hook"`, `"Runtime"`, `"Settings"`, `"Ipc"`, and `"SystemUiEventHub"` errors are
     * always logged regardless of master/sub toggles.
     */
    @Suppress("NOTHING_TO_INLINE")
    inline fun e(tag: String, msg: String, tr: Throwable? = null) {
        if (isMasterEnabled || tag == "Hook" || tag == "Runtime" ||
            tag == "Settings" || tag == "Ipc" || tag == "SystemUiEventHub"
        ) {
            runCatching { logger.e("PXTK_$tag", msg, tr) }
        }
    }

    /**
     * Logs an error message with a bracketed `[status]` prefix and optional [Throwable].
     * Critical `"Hook"`, `"Runtime"`, `"Settings"`, `"Ipc"`, and `"SystemUiEventHub"` errors are
     * always logged regardless of master/sub toggles.
     */
    @Suppress("NOTHING_TO_INLINE")
    inline fun e(tag: String, status: String, msg: String, tr: Throwable? = null) {
        if (isMasterEnabled || tag == "Hook" || tag == "Runtime" ||
            tag == "Settings" || tag == "Ipc" || tag == "SystemUiEventHub"
        ) {
            runCatching { logger.e("PXTK_$tag", "[$status] $msg", tr) }
        }
    }

    /** Logs a warning message if master and category toggles are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun w(tag: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.w("PXTK_$tag", msg) }
        }
    }

    /** Logs a lazily formatted warning message only when master and category toggles are enabled. */
    inline fun w(tag: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.w("PXTK_$tag", msg()) }
        }
    }

    /** Logs a warning message with a bracketed `[status]` prefix if master and sub-toggle are enabled. */
    @Suppress("NOTHING_TO_INLINE")
    inline fun w(tag: String, status: String, msg: String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.w("PXTK_$tag", "[$status] $msg") }
        }
    }

    /** Logs a lazily formatted warning message with `[status]` prefix only when enabled. */
    inline fun w(tag: String, status: String, crossinline msg: () -> String) {
        if (isMasterEnabled && isSubEnabled(tag)) {
            runCatching { logger.w("PXTK_$tag", "[$status] ${msg()}") }
        }
    }

    /**
     * Evaluates whether logging is enabled for the functional category associated with [tag].
     *
     * @param tag Category tag string passed to [Logger] calls.
     * @return True if logs for [tag] should be emitted when master logging is enabled.
     */
    fun isSubEnabled(tag: String): Boolean {
        return when (tag) {
            "Security", "EasyUnlock", "Screenshot", "HideVpn" -> logSecurity
            "Interface", "ClearAll", "Traffic", "Battery", "EnergyRing" -> logInterface
            "DT2S" -> logGestures
            "QuickSettings" -> logQuickSettings
            else -> true
        }
    }

    /** Resets attachment state for unit tests. */
    internal fun resetForTest() {
        attachedToSettings.set(false)
        lastBroadcastKey = ""
        lastBroadcastTime = 0L
    }
}
