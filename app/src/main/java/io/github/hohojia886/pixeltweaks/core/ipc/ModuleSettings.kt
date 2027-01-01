@file:Suppress("DEPRECATION")

package io.github.hohojia886.pixeltweaks.core.ipc

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.net.toUri
import io.github.hohojia886.pixeltweaks.core.config.PrefValueType
import io.github.hohojia886.pixeltweaks.core.config.PreferenceDefaults
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.getFlexibleLongExtra
import io.github.libxposed.api.XposedModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Describes a settings state delta delivered to subscribed hooks.
 *
 * @property changedKeys Preference keys whose resolved value was updated or reconciled.
 * @property isFullSync True when dispatched by bulk sync (`ACTION_SETTINGS_SYNC`) or initial DE reconciliation;
 * false when dispatched by an explicit single-setting user toggle.
 */
data class SettingsChangeEvent(
    val changedKeys: Set<String>,
    val isFullSync: Boolean,
)

/**
 * Per-process single source of truth for module preferences inside hooked processes.
 *
 * Unifies three complementary update channels so settings apply reliably across LSPosed, Vector,
 * Direct Boot restarts, and framework switches without poisoning missing keys with hardcoded defaults:
 * 1. `XposedModule.getRemotePreferences` initial load + `OnSharedPreferenceChangeListener` live updates.
 * 2. Targeted `SETTINGS_SYNC` / `SETTING_CHANGED` broadcasts dispatched via [BroadcastSender].
 * 3. Device-Protected `RemotePrefProvider` reconciliation (`reconcileWithDeviceProtectedStorage`) using
 *    a valid process Application context and `_prefs_revision` ordering to override stale RemotePrefs caches.
 */
object ModuleSettings {

    private const val TAG = "Settings"

    private data class ObserverEntry(
        val keys: Set<String>,
        val listener: (SettingsChangeEvent) -> Unit,
    )

    private val values = ConcurrentHashMap<String, Any>()
    private val observers = CopyOnWriteArrayList<ObserverEntry>()
    private val stateLock = Any()

    // SharedPreferences keeps listeners in a WeakHashMap, so we MUST retain a strong reference.
    private var boundRemotePrefs: SharedPreferences? = null
    private var remotePrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    @Volatile private var currentRevision: Long = 0L
    @Volatile private var loadedAnyRemoteKeys: Boolean = false

    /** Indicates whether a non-empty DE bundle has been reconciled from [RemotePrefProvider]. */
    @Volatile var isDeReconciled: Boolean = false
        private set

    /**
     * Initializes [ModuleSettings] from `XposedModule.getRemotePreferences` and subscribes to live changes.
     * Only reads keys actually present in `prefs.all` so empty RemotePreferences caches never masquerade
     * as explicit user overrides.
     *
     * @param module Active [XposedModule] instance for the hooked process.
     */
    fun initialize(module: XposedModule) {
        val prefs = runCatching {
            module.getRemotePreferences(IpcContract.PREF_NAME)
        }.onFailure { e ->
            Logger.e(TAG, "Error", "RemotePreferences unavailable during initialization: ${e.message}", e)
        }.getOrNull() ?: return

        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, changedKey ->
            if (changedKey == null) return@OnSharedPreferenceChangeListener
            handleRemotePrefChanged(sp, changedKey)
        }

        synchronized(stateLock) {
            remotePrefsListener?.let { prevListener ->
                runCatching { boundRemotePrefs?.unregisterOnSharedPreferenceChangeListener(prevListener) }
            }
            boundRemotePrefs = prefs
            remotePrefsListener = listener

            val allEntries = runCatching { prefs.all }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed reading RemotePreferences.all", e)
            }.getOrNull()

            if (!allEntries.isNullOrEmpty()) {
                loadedAnyRemoteKeys = true
                allEntries.forEach { (k, rawVal) ->
                    normalizeForKey(k, rawVal)?.let { normalized ->
                        values[k] = normalized
                    }
                }
                val rev = (values[PreferenceKeys.PREFS_REVISION] as? Number)?.toLong() ?: 0L
                if (rev > currentRevision) {
                    currentRevision = rev
                }
                Logger.i(TAG, "Sync", "Loaded ${values.size} RemotePreferences key(s) (rev=$currentRevision)")
            } else {
                loadedAnyRemoteKeys = false
                Logger.d(TAG, "Sync", "RemotePreferences currently empty; awaiting DE reconciliation or sync broadcast")
            }

            runCatching {
                prefs.registerOnSharedPreferenceChangeListener(listener)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed registering RemotePreferences change listener", e)
            }
        }
    }

    /**
     * Reconciles in-memory settings against the companion app's Device-Protected `RemotePrefProvider`.
     * Must only be called with a valid process [Context] (real `Application` context or `system_server`)
     * so `AMS`/`AppOps` package verification succeeds.
     *
     * Overwrites in-memory values when `RemotePreferences` was empty OR when DE carries an equal or newer
     * `_prefs_revision` (`deRev >= currentRevision`, treating DE storage as the synchronous source of truth).
     * Even when stale revisions exist, backfills any missing keys absent from `RemotePreferences`.
     *
     * @param context Valid Application or SystemServer [Context].
     * @return `true` when [RemotePrefProvider] returned a populated settings bundle; `false` otherwise.
     */
    fun reconcileWithDeviceProtectedStorage(context: Context): Boolean {
        val cpBundle = runCatching {
            context.contentResolver.call(IpcContract.PROVIDER_URI.toUri(), "get", null, null)
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed querying RemotePrefProvider for DE reconciliation", e)
        }.getOrNull()

        if (cpBundle == null || cpBundle.isEmpty) {
            Logger.d(TAG, "Sync", "RemotePrefProvider returned empty bundle; skipping DE reconciliation")
            return false
        }

        val changedKeys = linkedSetOf<String>()
        synchronized(stateLock) {
            val deRev = (cpBundle.get(PreferenceKeys.PREFS_REVISION) as? Number)?.toLong() ?: 0L
            val shouldOverwrite = !loadedAnyRemoteKeys || deRev >= currentRevision

            cpBundle.keySet().forEach { key ->
                val normalized = normalizeForKey(key, cpBundle.get(key)) ?: return@forEach
                val existing = values[key]
                if (shouldOverwrite) {
                    if (existing != normalized) {
                        values[key] = normalized
                        changedKeys.add(key)
                    }
                } else if (existing == null) {
                    values[key] = normalized
                    changedKeys.add(key)
                }
            }

            if (deRev > currentRevision) {
                currentRevision = deRev
            }
            if (cpBundle.keySet().isNotEmpty()) {
                loadedAnyRemoteKeys = true
                isDeReconciled = true
            }
        }

        if (changedKeys.isNotEmpty()) {
            Logger.i(TAG, "Sync", "DE reconciliation updated ${changedKeys.size} key(s) (rev=$currentRevision)")
            dispatchChange(SettingsChangeEvent(changedKeys = changedKeys, isFullSync = true))
        } else {
            Logger.d(TAG, "Sync", "DE reconciliation complete; cache already up-to-date (rev=$currentRevision)")
        }
        return true
    }

    /**
     * Applies a verified IPC broadcast (`SETTINGS_SYNC` or `SETTING_CHANGED`) to the settings store
     * and notifies subscribed feature hooks whose watched keys changed.
     *
     * @param intent Incoming verified IPC [Intent].
     */
    fun applyBroadcast(intent: Intent) {
        val action = intent.action ?: return
        val changedKeys = linkedSetOf<String>()
        var isFullSync = false

        when (action) {
            IpcContract.ACTION_SETTINGS_SYNC -> {
                isFullSync = true
                val extras = intent.extras ?: return
                synchronized(stateLock) {
                    val incomingRev = intent.getFlexibleLongExtra(PreferenceKeys.PREFS_REVISION, 0L)
                    if (incomingRev > 0L && incomingRev < currentRevision) {
                        Logger.d(TAG, "Sync", "Ignoring stale SETTINGS_SYNC (incomingRev=$incomingRev < currentRev=$currentRevision)")
                        return
                    }
                    extras.keySet().forEach { key ->
                        val normalized = normalizeForKey(key, extras.get(key)) ?: return@forEach
                        if (values[key] != normalized) {
                            values[key] = normalized
                            changedKeys.add(key)
                        }
                    }
                    if (incomingRev > currentRevision) {
                        currentRevision = incomingRev
                    }
                }
                if (changedKeys.isNotEmpty()) {
                    Logger.i(TAG, "Sync", "Full broadcast sync updated ${changedKeys.size} key(s) (rev=$currentRevision)")
                } else {
                    Logger.d(TAG, "Sync", "Full broadcast sync applied with no key deltas")
                }
            }
            IpcContract.ACTION_SETTING_CHANGED -> {
                val key = intent.getStringExtra(PreferenceKeys.EXTRA_KEY) ?: return
                val extras = intent.extras ?: return
                val rawValue = extras.get(PreferenceKeys.EXTRA_VALUE) ?: return
                val normalized = normalizeForKey(key, rawValue) ?: return

                synchronized(stateLock) {
                    val incomingRev = intent.getFlexibleLongExtra(PreferenceKeys.PREFS_REVISION, 0L)
                    if (incomingRev > 0L && incomingRev < currentRevision) {
                        Logger.d(TAG, "Sync", "Ignoring stale SETTING_CHANGED [$key] (incomingRev=$incomingRev < currentRev=$currentRevision)")
                        return
                    }
                    if (incomingRev > currentRevision) {
                        currentRevision = incomingRev
                    }
                    val prev = values[key]
                    // Always notify timestamp-sensitive toggles (AllowDowngrade / BypassSignature / TabletMode)
                    // when explicitly flipped via broadcast so timeouts and explicit user toggles never drop.
                    val forceNotify = key == PreferenceKeys.ALLOW_DOWNGRADE ||
                        key == PreferenceKeys.BYPASS_SIGNATURE ||
                        key == PreferenceKeys.ENABLE_TABLET_MODE
                    if (prev != normalized || forceNotify) {
                        values[key] = normalized
                        changedKeys.add(key)
                    }
                }
                if (changedKeys.isNotEmpty()) {
                    Logger.i(TAG, "Sync", "Setting [$key] updated via broadcast -> $normalized")
                }
            }
        }

        if (changedKeys.isNotEmpty()) {
            dispatchChange(SettingsChangeEvent(changedKeys = changedKeys, isFullSync = isFullSync))
        }
    }

    /**
     * Registers a [listener] invoked whenever any key in [keys] changes via `RemotePreferences`,
     * DE reconciliation, or IPC broadcast. Pass empty [keys] to observe every key change.
     *
     * @param keys Set of [PreferenceKeys] watched by the caller.
     * @param listener Callback invoked with a [SettingsChangeEvent] containing intersecting deltas.
     */
    fun observe(keys: Set<String>, listener: (SettingsChangeEvent) -> Unit) {
        observers.add(ObserverEntry(keys = keys, listener = listener))
    }

    /** Returns true if [key] currently holds an explicitly loaded value. */
    fun contains(key: String): Boolean = values.containsKey(key)

    /** Returns the boolean value for [key], falling back to [PreferenceDefaults] if unset. */
    fun getBoolean(key: String, fallback: Boolean = PreferenceDefaults.defaultBoolean(key)): Boolean {
        return when (val v = values[key]) {
            is Boolean -> v
            is String -> v.toBooleanStrictOrNull() ?: fallback
            else -> fallback
        }
    }

    /** Returns the integer value for [key], falling back to [PreferenceDefaults] if unset. */
    fun getInt(key: String, fallback: Int = PreferenceDefaults.defaultInt(key)): Int {
        return when (val v = values[key]) {
            is Int -> v
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: fallback
            else -> fallback
        }
    }

    /** Returns the float value for [key], falling back to [PreferenceDefaults] if unset. */
    fun getFloat(key: String, fallback: Float = PreferenceDefaults.defaultFloat(key)): Float {
        return when (val v = values[key]) {
            is Float -> v
            is Number -> v.toFloat()
            is String -> v.toFloatOrNull() ?: fallback
            else -> fallback
        }
    }

    /** Returns the long value for [key], falling back to [PreferenceDefaults] if unset. */
    fun getLong(key: String, fallback: Long = PreferenceDefaults.defaultLong(key)): Long {
        return when (val v = values[key]) {
            is Long -> v
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: fallback
            else -> fallback
        }
    }

    /** Returns the string value for [key], falling back to [PreferenceDefaults] if unset. */
    fun getString(key: String, fallback: String = PreferenceDefaults.defaultString(key)): String {
        return (values[key] as? String) ?: fallback
    }

    /** Updates a single setting directly in memory (intended for unit tests and local hook writes). */
    internal fun putForTest(key: String, value: Any) {
        normalizeForKey(key, value)?.let { values[key] = it }
    }

    /** Clears all cached values, observers, and RemotePreferences handles for test isolation. */
    internal fun resetForTest() {
        synchronized(stateLock) {
            remotePrefsListener?.let { prevListener ->
                runCatching { boundRemotePrefs?.unregisterOnSharedPreferenceChangeListener(prevListener) }
            }
            boundRemotePrefs = null
            remotePrefsListener = null
            values.clear()
            observers.clear()
            currentRevision = 0L
            loadedAnyRemoteKeys = false
            isDeReconciled = false
        }
    }

    private fun handleRemotePrefChanged(prefs: SharedPreferences, key: String) {
        val rawValue = runCatching { prefs.all[key] }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed reading updated RemotePreferences key [$key]", e)
        }.getOrNull() ?: return

        val normalized = normalizeForKey(key, rawValue) ?: return
        var changed = false
        synchronized(stateLock) {
            loadedAnyRemoteKeys = true
            if (key == PreferenceKeys.PREFS_REVISION) {
                val rev = (normalized as? Number)?.toLong() ?: 0L
                if (rev > currentRevision) {
                    currentRevision = rev
                }
            }
            if (values[key] != normalized) {
                values[key] = normalized
                changed = true
            }
        }

        if (changed) {
            if (key != PreferenceKeys.PREFS_REVISION) {
                Logger.i(TAG, "Sync", "RemotePreference [$key] updated -> $normalized")
            }
            dispatchChange(SettingsChangeEvent(changedKeys = setOf(key), isFullSync = false))
        }
    }

    private fun dispatchChange(event: SettingsChangeEvent) {
        observers.forEach { entry ->
            if (entry.keys.isEmpty() || event.changedKeys.any { it in entry.keys }) {
                runCatching {
                    entry.listener.invoke(event)
                }.onFailure { e ->
                    Logger.e(TAG, "Error", "Settings observer failed for keys=${event.changedKeys}", e)
                }
            }
        }
    }

    private fun normalizeForKey(key: String, raw: Any?): Any? {
        if (raw == null) return null
        return when (PreferenceDefaults.valueTypeOf(key)) {
            PrefValueType.BOOLEAN -> when (raw) {
                is Boolean -> raw
                is String -> raw.toBooleanStrictOrNull()
                else -> null
            }
            PrefValueType.INT -> when (raw) {
                is Int -> raw
                is Number -> raw.toInt()
                is String -> raw.toIntOrNull()
                else -> null
            }
            PrefValueType.FLOAT -> when (raw) {
                is Float -> raw
                is Number -> raw.toFloat()
                is String -> raw.toFloatOrNull()
                else -> null
            }
            PrefValueType.LONG -> when (raw) {
                is Long -> raw
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            }
            PrefValueType.STRING -> raw.toString()
            null -> when (raw) {
                is Boolean, is Int, is Float, is Long, is String -> raw
                else -> null
            }
        }
    }
}
