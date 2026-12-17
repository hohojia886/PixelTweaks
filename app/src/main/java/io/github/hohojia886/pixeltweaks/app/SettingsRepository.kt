package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState
import io.github.hohojia886.pixeltweaks.core.config.PreferenceDefaults
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.libxposed.service.XposedService

/**
 * Process-wide data repository handling dual Credential-Encrypted (CE) and Device-Protected (DE)
 * persistence, monotonic revision tracking, `RemotePreferences` syncing via [XposedServiceHolder],
 * and cross-process IPC broadcasts via [BroadcastSender].
 */
class SettingsRepository internal constructor(
    private val context: Context,
    registerServiceHook: Boolean = true,
) {

    private val cePrefs: SharedPreferences by lazy {
        context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
    }

    private val dePrefs: SharedPreferences by lazy {
        val deContext = context.createDeviceProtectedStorageContext()
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
    }

    private val writeLock = Any()

    init {
        if (registerServiceHook) {
            XposedServiceHolder.onServiceBound { service ->
                syncRemotePrefs(service)
            }
        }
        initDefaultsIfNeeded()
    }

    /**
     * Pushes all Device-Protected preferences (including `_prefs_revision`) into LSPosed / Vector
     * `RemotePreferences` via [service].
     *
     * @param service Active [XposedService] binder connection.
     */
    fun syncRemotePrefs(service: XposedService? = XposedServiceHolder.currentService) {
        val activeService = service ?: return
        synchronized(writeLock) {
            runCatching {
                val remotePrefs = activeService.getRemotePreferences(IpcContract.PREF_NAME)
                val edit = remotePrefs.edit()
                dePrefs.all.forEach { (k, v) ->
                    writeIntoEditor(edit, k, v)
                }
                if (!dePrefs.contains(PreferenceKeys.PREFS_REVISION)) {
                    val rev = nextRevision()
                    dePrefs.edit(commit = true) { putLong(PreferenceKeys.PREFS_REVISION, rev) }
                    cePrefs.edit(commit = true) { putLong(PreferenceKeys.PREFS_REVISION, rev) }
                    edit.putLong(PreferenceKeys.PREFS_REVISION, rev)
                }
                edit.commit()
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed to sync RemotePreferences via XposedService", e)
            }
        }
    }

    /**
     * Loads the initial settings state from DE preferences into [SettingsUiState].
     *
     * @return Populated immutable [SettingsUiState] containing current preference values.
     */
    fun loadInitialState(): SettingsUiState {
        return SettingsUiState(
            currentLanguageTag = dePrefs.getString(PreferenceKeys.APP_LANGUAGE, PreferenceDefaults.defaultString(PreferenceKeys.APP_LANGUAGE)) ?: "",
            enableBatteryInfo = dePrefs.getBoolean(PreferenceKeys.ENABLE_BATTERY_INFO, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_BATTERY_INFO)),
            cameraEnergyRing = dePrefs.getBoolean(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)),
            ringRadiusOffset = dePrefs.getFloat(PreferenceKeys.RING_RADIUS_OFFSET, PreferenceDefaults.defaultFloat(PreferenceKeys.RING_RADIUS_OFFSET)),
            ringStrokeWidth = dePrefs.getFloat(PreferenceKeys.RING_STROKE_WIDTH, PreferenceDefaults.defaultFloat(PreferenceKeys.RING_STROKE_WIDTH)),
            ringOnlyCharging = dePrefs.getBoolean(PreferenceKeys.RING_ONLY_CHARGING, PreferenceDefaults.defaultBoolean(PreferenceKeys.RING_ONLY_CHARGING)),
            ringRotation = dePrefs.getBoolean(PreferenceKeys.ENABLE_RING_ROTATION, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_RING_ROTATION)),
            unrestrictedScreenshots = dePrefs.getBoolean(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_UNRESTRICTED_SCREENSHOTS)),
            easyUnlock = dePrefs.getBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK)),
            easyUnlockReboot = dePrefs.getBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT)),
            allowDowngrade = dePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, PreferenceDefaults.defaultBoolean(PreferenceKeys.ALLOW_DOWNGRADE)),
            bypassSignature = dePrefs.getBoolean(PreferenceKeys.BYPASS_SIGNATURE, PreferenceDefaults.defaultBoolean(PreferenceKeys.BYPASS_SIGNATURE)),
            clearAll = dePrefs.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_CLEAR_ALL)),
            tabletMode = dePrefs.getBoolean(PreferenceKeys.ENABLE_TABLET_MODE, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_TABLET_MODE)),
            networkTraffic = dePrefs.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC)),
            statusbarBatteryPercent = dePrefs.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)),
            hideVpnIcon = dePrefs.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON)),
            trafficInterval = dePrefs.getInt(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL, PreferenceDefaults.defaultInt(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL)),
            trafficFontSize = dePrefs.getFloat(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE, PreferenceDefaults.defaultFloat(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE)),
            trafficThreshold = dePrefs.getInt(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD, PreferenceDefaults.defaultInt(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD)),
            dtLauncher = dePrefs.getBoolean(PreferenceKeys.ENABLE_DT_LAUNCHER, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_DT_LAUNCHER)),
            dtLockscreen = dePrefs.getBoolean(PreferenceKeys.ENABLE_DT_LOCKSCREEN, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_DT_LOCKSCREEN)),
            dtStatusbar = dePrefs.getBoolean(PreferenceKeys.ENABLE_DT_STATUSBAR, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_DT_STATUSBAR)),
            qsWifiFix = dePrefs.getBoolean(PreferenceKeys.ENABLE_QS_WIFI_FIX, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_QS_WIFI_FIX)),
            masterLog = dePrefs.getBoolean(PreferenceKeys.ENABLE_MASTER_LOG, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_MASTER_LOG)),
            logSecurity = dePrefs.getBoolean(PreferenceKeys.LOG_SECURITY, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_SECURITY)),
            logInterface = dePrefs.getBoolean(PreferenceKeys.LOG_INTERFACE, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_INTERFACE)),
            logGestures = dePrefs.getBoolean(PreferenceKeys.LOG_GESTURES, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_GESTURES)),
            logQuickSettings = dePrefs.getBoolean(PreferenceKeys.LOG_QUICK_SETTINGS, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_QUICK_SETTINGS)),
        )
    }

    /**
     * Persists a single preference [key]/[value] atomically to CE, DE, and bound `RemotePreferences`,
     * bumping the monotonic `_prefs_revision` token.
     *
     * @param key Setting key identifier defined in [PreferenceKeys].
     * @param value Primitive value (`Boolean`, `Int`, `Float`, `Long`, `String`) to persist.
     */
    fun savePreference(key: String, value: Any) {
        savePreferences(mapOf(key to value))
    }

    /**
     * Persists multiple preference entries atomically in a single commit per storage layer
     * while advancing `_prefs_revision`.
     *
     * @param entries Map of [PreferenceKeys] to primitive values.
     */
    fun savePreferences(entries: Map<String, Any>) {
        if (entries.isEmpty()) return
        synchronized(writeLock) {
            val rev = nextRevision()
            val ceEdit = cePrefs.edit()
            val deEdit = dePrefs.edit()

            entries.forEach { (k, v) ->
                writeIntoEditor(ceEdit, k, v)
                writeIntoEditor(deEdit, k, v)
            }
            ceEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
            deEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
            ceEdit.commit()
            deEdit.commit()

            runCatching {
                val remotePrefs = XposedServiceHolder.currentService?.getRemotePreferences(IpcContract.PREF_NAME)
                val remoteEdit = remotePrefs?.edit()
                if (remoteEdit != null) {
                    entries.forEach { (k, v) ->
                        writeIntoEditor(remoteEdit, k, v)
                    }
                    remoteEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
                    remoteEdit.commit()
                }
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed writing preferences to RemotePreferences", e)
            }
        }
    }

    /**
     * Dispatches a targeted IPC broadcast for a single setting change.
     *
     * @param key Setting key modified.
     * @param value Updated primitive value.
     */
    fun dispatchUpdateBroadcast(key: String, value: Any) {
        BroadcastSender.sendUpdateBroadcast(context, key, value, currentRevision())
    }

    /**
     * Synchronizes all active DE preferences across hooked target processes via [BroadcastSender],
     * and ensures `RemotePreferences` matches DE if [XposedService] is connected.
     */
    fun syncAll() {
        syncRemotePrefs()
        BroadcastSender.syncAllSettings(context, dePrefs)
    }

    /**
     * Resets transient security bypass toggles (`ALLOW_DOWNGRADE`, `BYPASS_SIGNATURE`, timestamps,
     * `IS_FIRST_UNLOCK_DONE`) on boot/unlock and triggers full cross-process synchronization.
     */
    fun resetTransientSecurityOnBoot() {
        savePreferences(
            mapOf(
                PreferenceKeys.ALLOW_DOWNGRADE to false,
                PreferenceKeys.BYPASS_SIGNATURE to false,
                PreferenceKeys.DOWNGRADE_TIMESTAMP to 0L,
                PreferenceKeys.SIGNATURE_TIMESTAMP to 0L,
                PreferenceKeys.IS_FIRST_UNLOCK_DONE to false,
            )
        )
        syncAll()
    }

    /** Returns the wall-clock timestamp (ms) when downgrade bypass was last activated. */
    fun getDowngradeTimestamp(): Long = dePrefs.getLong(PreferenceKeys.DOWNGRADE_TIMESTAMP, 0L)

    /** Returns the wall-clock timestamp (ms) when signature bypass was last activated. */
    fun getSignatureTimestamp(): Long = dePrefs.getLong(PreferenceKeys.SIGNATURE_TIMESTAMP, 0L)

    /** Returns the current persisted monotonic revision token. */
    internal fun currentRevision(): Long = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)

    private fun initDefaultsIfNeeded() {
        synchronized(writeLock) {
            if (!cePrefs.contains(PreferenceKeys.ENABLE_NETWORK_TRAFFIC) && !dePrefs.contains(PreferenceKeys.ENABLE_NETWORK_TRAFFIC)) {
                savePreferences(PreferenceDefaults.SEED_DEFAULTS)
                syncAll()
            } else {
                val ceMissing = linkedMapOf<String, Any>()
                val deMissing = linkedMapOf<String, Any>()

                cePrefs.all.forEach { (k, v) ->
                    if (v != null && k != LEGACY_QS_DATA_FIX_KEY && !dePrefs.contains(k)) {
                        deMissing[k] = v
                    }
                }
                dePrefs.all.forEach { (k, v) ->
                    if (v != null && k != LEGACY_QS_DATA_FIX_KEY && !cePrefs.contains(k)) {
                        ceMissing[k] = v
                    }
                }

                // Backfill newly introduced preference keys and clean removed legacy keys if absent
                val needsRevision = !dePrefs.contains(PreferenceKeys.PREFS_REVISION)
                val rev = if (needsRevision) nextRevision() else currentRevision()

                if (deMissing.isNotEmpty() || needsRevision || dePrefs.contains(LEGACY_QS_DATA_FIX_KEY)) {
                    dePrefs.edit(commit = true) {
                        deMissing.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                        remove(LEGACY_QS_DATA_FIX_KEY)
                        if (needsRevision) putLong(PreferenceKeys.PREFS_REVISION, rev)
                    }
                }
                if (ceMissing.isNotEmpty() || needsRevision || cePrefs.contains(LEGACY_QS_DATA_FIX_KEY)) {
                    cePrefs.edit(commit = true) {
                        ceMissing.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                        remove(LEGACY_QS_DATA_FIX_KEY)
                        if (needsRevision) putLong(PreferenceKeys.PREFS_REVISION, rev)
                    }
                }

                syncAll()
            }
        }
    }

    private fun nextRevision(): Long {
        val current = maxOf(
            dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L),
            cePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L),
        )
        return maxOf(current + 1L, System.currentTimeMillis())
    }

    private fun writeIntoEditor(editor: SharedPreferences.Editor, key: String, value: Any?) {
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Float -> editor.putFloat(key, value)
            is Long -> editor.putLong(key, value)
            is String -> editor.putString(key, value)
        }
    }

    companion object {
        private const val TAG = "Ipc"
        private const val LEGACY_QS_DATA_FIX_KEY = "enable_qs_data_fix"

        @Volatile private var instance: SettingsRepository? = null

        /**
         * Returns the process-wide [SettingsRepository] singleton bound to the application Context.
         *
         * @param context Any host [Context] (automatically unwrapped to `applicationContext`).
         * @return Singleton [SettingsRepository] instance.
         */
        fun getInstance(context: Context): SettingsRepository {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext ?: context).also {
                    instance = it
                }
            }
        }

        /** Clears the cached singleton instance for isolated unit testing. */
        internal fun resetForTest() {
            synchronized(this) {
                instance = null
            }
        }
    }
}
