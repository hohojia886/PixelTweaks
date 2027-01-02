package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import androidx.core.content.edit
import io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState
import io.github.hohojia886.pixeltweaks.core.config.PreferenceDefaults
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.libxposed.service.XposedService
import java.util.concurrent.Executors

/**
 * Process-wide data repository handling dual Credential-Encrypted (CE) and Device-Protected (DE)
 * persistence, monotonic revision tracking, `RemotePreferences` syncing via [XposedServiceHolder],
 * and cross-process IPC broadcasts via [BroadcastSender].
 *
 * All CE accesses are strictly gated behind [UserManager.isUserUnlocked] and defensive catches so
 * Direct Boot startups (`PixelTweaksApp`, `RemotePrefProvider`, `ACTION_LOCKED_BOOT_COMPLETED`)
 * never crash with `IllegalStateException` before first user unlock.
 */
class SettingsRepository internal constructor(
    private val context: Context,
    registerServiceHook: Boolean = true,
) {

    @Volatile private var cachedCePrefs: SharedPreferences? = null
    @Volatile private var ceReconciledAfterUnlock: Boolean = false

    private val dePrefs: SharedPreferences by lazy {
        val deContext = context.createDeviceProtectedStorageContext()
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
    }

    private val writeLock = Any()

    init {
        if (registerServiceHook) {
            XposedServiceHolder.onServiceBound { service ->
                val snapshot = synchronized(writeLock) {
                    syncRemotePrefs(service)
                    HashMap(dePrefs.all)
                }
                BroadcastSender.syncAllSettings(context, snapshot)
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
                    if (!isInternalKey(k)) {
                        writeIntoEditor(edit, k, v)
                    }
                }
                if (!dePrefs.contains(PreferenceKeys.PREFS_REVISION)) {
                    val rev = nextRevision()
                    dePrefs.edit(commit = true) { putLong(PreferenceKeys.PREFS_REVISION, rev) }
                    getCePrefsOrNull()?.edit(commit = true) { putLong(PreferenceKeys.PREFS_REVISION, rev) }
                    edit.putLong(PreferenceKeys.PREFS_REVISION, rev)
                }
                edit.commit()
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed to sync RemotePreferences via XposedService", e)
            }
        }
    }

    /**
     * Reconciles DE and CE storage once the user has unlocked Credential-Encrypted storage.
     * Safe to invoke during Direct Boot (no-ops cleanly while user storage remains locked).
     */
    fun reconcileCeStorageIfUnlocked() {
        val shouldSync = synchronized(writeLock) {
            reconcileCeStorageLocked()
        }
        if (shouldSync) {
            syncAllAsync()
        }
    }

    private fun reconcileCeStorageLocked(): Boolean {
        if (ceReconciledAfterUnlock) return false
        val ce = getCePrefsOrNull() ?: return false

        val isProvisionalDeSeed = dePrefs.getBoolean(DE_PROVISIONAL_SEED_KEY, false)
        val ceHasUserPrefs = ce.all.keys.any { k ->
            !isInternalKey(k) && k != PreferenceKeys.PREFS_REVISION
        }

        if (!ceHasUserPrefs && !dePrefs.contains(PreferenceKeys.ENABLE_NETWORK_TRAFFIC)) {
            savePreferences(PreferenceDefaults.SEED_DEFAULTS)
            ceReconciledAfterUnlock = true
            return true
        }

        if (isProvisionalDeSeed && ceHasUserPrefs) {
            // Preserve pre-existing CE settings when DE was only provisionally seeded during Direct Boot.
            val effectiveRev = nextRevision()
            val ceAll = ce.all.filterKeys { k -> !isInternalKey(k) }
            val ceMissing = dePrefs.all.filter { (k, v) ->
                v != null && !isInternalKey(k) && k != PreferenceKeys.PREFS_REVISION && !ce.contains(k)
            }

            dePrefs.edit(commit = true) {
                ceAll.forEach { (k, v) -> if (v != null) writeIntoEditor(this, k, v) }
                remove(DE_PROVISIONAL_SEED_KEY)
                remove(LEGACY_QS_DATA_FIX_KEY)
                putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
            ce.edit(commit = true) {
                ceMissing.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                remove(LEGACY_QS_DATA_FIX_KEY)
                putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
            ceReconciledAfterUnlock = true
            return true
        }

        if (isProvisionalDeSeed) {
            val deRev = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)
            val effectiveRev = if (deRev > 0L) deRev else nextRevision()
            val deSnapshot = dePrefs.all.filter { (k, v) -> v != null && !isInternalKey(k) }

            dePrefs.edit(commit = true) {
                remove(DE_PROVISIONAL_SEED_KEY)
                remove(LEGACY_QS_DATA_FIX_KEY)
                if (deRev <= 0L) putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
            ce.edit(commit = true) {
                deSnapshot.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
            ceReconciledAfterUnlock = true
            return false
        }

        val deMissing = linkedMapOf<String, Any>()
        val ceMissing = linkedMapOf<String, Any>()

        ce.all.forEach { (k, v) ->
            if (v != null && !isInternalKey(k) && !dePrefs.contains(k)) {
                deMissing[k] = v
            }
        }
        dePrefs.all.forEach { (k, v) ->
            if (v != null && !isInternalKey(k) && !ce.contains(k)) {
                ceMissing[k] = v
            }
        }

        val deRev = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)
        val ceRev = ce.getLong(PreferenceKeys.PREFS_REVISION, 0L)
        val hasBothRevisions = dePrefs.contains(PreferenceKeys.PREFS_REVISION) &&
            ce.contains(PreferenceKeys.PREFS_REVISION)
        val effectiveRev = if (hasBothRevisions) maxOf(deRev, ceRev) else nextRevision()
        val deNewerThanCe = deRev > ceRev
        val ceNewerThanDe = ceRev > deRev

        if (deMissing.isNotEmpty() ||
            ceNewerThanDe ||
            deRev != effectiveRev ||
            !dePrefs.contains(PreferenceKeys.PREFS_REVISION) ||
            dePrefs.contains(LEGACY_QS_DATA_FIX_KEY)
        ) {
            dePrefs.edit(commit = true) {
                if (ceNewerThanDe) {
                    ce.all.forEach { (k, v) ->
                        if (v != null && !isInternalKey(k)) {
                            writeIntoEditor(this, k, v)
                        }
                    }
                } else {
                    deMissing.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                }
                remove(LEGACY_QS_DATA_FIX_KEY)
                putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
        }

        if (ceMissing.isNotEmpty() ||
            deNewerThanCe ||
            ceRev != effectiveRev ||
            !ce.contains(PreferenceKeys.PREFS_REVISION) ||
            ce.contains(LEGACY_QS_DATA_FIX_KEY)
        ) {
            ce.edit(commit = true) {
                if (deNewerThanCe) {
                    dePrefs.all.forEach { (k, v) ->
                        if (v != null && !isInternalKey(k)) {
                            writeIntoEditor(this, k, v)
                        }
                    }
                } else {
                    ceMissing.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                }
                remove(LEGACY_QS_DATA_FIX_KEY)
                putLong(PreferenceKeys.PREFS_REVISION, effectiveRev)
            }
        }

        ceReconciledAfterUnlock = true
        return ceNewerThanDe
    }

    /**
     * Loads the initial settings state from DE preferences into [SettingsUiState], reconciling CE
     * storage beforehand if the user is already unlocked.
     *
     * @return Populated immutable [SettingsUiState] containing current preference values.
     */
    fun loadInitialState(): SettingsUiState {
        reconcileCeStorageIfUnlocked()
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
            qqsBrightnessSlider = dePrefs.getBoolean(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER)),
            qsAutoBrightness = dePrefs.getBoolean(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS)),
            pinOngoingNotifications = dePrefs.getBoolean(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)),
            lockscreenChargingDetails = dePrefs.getBoolean(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_LOCKSCREEN_CHARGING_DETAILS)),
            masterLog = dePrefs.getBoolean(PreferenceKeys.ENABLE_MASTER_LOG, PreferenceDefaults.defaultBoolean(PreferenceKeys.ENABLE_MASTER_LOG)),
            logSecurity = dePrefs.getBoolean(PreferenceKeys.LOG_SECURITY, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_SECURITY)),
            logInterface = dePrefs.getBoolean(PreferenceKeys.LOG_INTERFACE, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_INTERFACE)),
            logGestures = dePrefs.getBoolean(PreferenceKeys.LOG_GESTURES, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_GESTURES)),
            logQuickSettings = dePrefs.getBoolean(PreferenceKeys.LOG_QUICK_SETTINGS, PreferenceDefaults.defaultBoolean(PreferenceKeys.LOG_QUICK_SETTINGS)),
        )
    }

    /**
     * Persists a single preference [key]/[value] atomically to DE, CE (when unlocked), and bound
     * `RemotePreferences`, bumping the monotonic `_prefs_revision` token.
     *
     * @param key Setting key identifier defined in [PreferenceKeys].
     * @param value Primitive value (`Boolean`, `Int`, `Float`, `Long`, `String`) to persist.
     */
    fun savePreference(key: String, value: Any) {
        savePreferences(mapOf(key to value))
    }

    /**
     * Persists multiple preference entries in a single edit per storage layer while advancing
     * `_prefs_revision`. Uses non-blocking `apply()` and background `RemotePreferences` writes by
     * default; pass [commitSync] = `true` from boot/background receivers needing synchronous fsync.
     *
     * @param entries Map of [PreferenceKeys] to primitive values.
     * @param commitSync Whether to block on `commit()` and inline `RemotePreferences` IPC.
     */
    fun savePreferences(entries: Map<String, Any>, commitSync: Boolean = false) {
        if (entries.isEmpty()) return
        val remoteEntries = synchronized(writeLock) {
            val rev = nextRevision()
            val ce = getCePrefsOrNull()

            val deEdit = dePrefs.edit()
            entries.forEach { (k, v) -> writeIntoEditor(deEdit, k, v) }
            deEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
            if (commitSync) deEdit.commit() else deEdit.apply()

            if (ce != null) {
                runCatching {
                    val ceEdit = ce.edit()
                    entries.forEach { (k, v) -> writeIntoEditor(ceEdit, k, v) }
                    ceEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
                    if (commitSync) ceEdit.commit() else ceEdit.apply()
                }.onFailure { e ->
                    Logger.e(TAG, "Error", "Failed writing preferences to CE storage", e)
                }
            }

            if (commitSync) {
                writeRemotePrefs(entries, rev)
                null
            } else if (XposedServiceHolder.currentService != null) {
                entries to rev
            } else {
                null
            }
        }
        if (remoteEntries != null) {
            val (snapshot, rev) = remoteEntries
            syncExecutor.execute {
                synchronized(writeLock) {
                    writeRemotePrefs(snapshot, rev)
                }
            }
        }
    }

    private fun writeRemotePrefs(entries: Map<String, Any>, rev: Long) {
        runCatching {
            val remotePrefs = XposedServiceHolder.currentService?.getRemotePreferences(IpcContract.PREF_NAME)
            val remoteEdit = remotePrefs?.edit()
            if (remoteEdit != null) {
                entries.forEach { (k, v) -> writeIntoEditor(remoteEdit, k, v) }
                remoteEdit.putLong(PreferenceKeys.PREFS_REVISION, rev)
                remoteEdit.commit()
            }
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed writing preferences to RemotePreferences", e)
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
        val snapshot = synchronized(writeLock) {
            syncRemotePrefs()
            HashMap(dePrefs.all)
        }
        BroadcastSender.syncAllSettings(context, snapshot)
    }

    /**
     * Dispatches [syncAll] onto the daemon background sync executor so Activity `onResume`/`onPause`
     * synchronization completes cleanly even if a UI coroutine scope is cancelled immediately after exit.
     */
    fun syncAllAsync() {
        syncExecutor.execute {
            runCatching {
                syncAll()
            }.onFailure { e ->
                Logger.e(TAG, "Sync", "Background settings sync failed", e)
            }
        }
    }

    /** Requests live hook health snapshots from active hooked processes. */
    fun requestHealthReports() {
        BroadcastSender.requestHealthReports(context)
    }

    /**
     * Resets transient security bypass toggles (`ALLOW_DOWNGRADE`, `BYPASS_SIGNATURE`, timestamps)
     * once per boot sequence (when [bootCount] `>= 0`) and triggers full cross-process sync.
     */
    fun resetTransientSecurityOnBoot(bootCount: Int = -1) {
        val shouldReset = synchronized(writeLock) {
            if (bootCount >= 0 && dePrefs.getInt(LAST_RESET_BOOT_COUNT_KEY, -1) == bootCount) {
                false
            } else {
                true
            }
        }
        if (shouldReset) {
            savePreferences(
                mapOf(
                    PreferenceKeys.ALLOW_DOWNGRADE to false,
                    PreferenceKeys.BYPASS_SIGNATURE to false,
                    PreferenceKeys.DOWNGRADE_TIMESTAMP to 0L,
                    PreferenceKeys.SIGNATURE_TIMESTAMP to 0L,
                ),
                commitSync = true,
            )
            if (bootCount >= 0) {
                synchronized(writeLock) {
                    dePrefs.edit(commit = true) {
                        putInt(LAST_RESET_BOOT_COUNT_KEY, bootCount)
                    }
                }
            }
        }
        syncAll()
    }

    /** Returns the wall-clock timestamp (ms) when downgrade bypass was last activated. */
    fun getDowngradeTimestamp(): Long = dePrefs.getLong(PreferenceKeys.DOWNGRADE_TIMESTAMP, 0L)

    /** Returns the wall-clock timestamp (ms) when signature bypass was last activated. */
    fun getSignatureTimestamp(): Long = dePrefs.getLong(PreferenceKeys.SIGNATURE_TIMESTAMP, 0L)

    /** Returns the current persisted monotonic revision token. */
    internal fun currentRevision(): Long = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)

    private fun isInternalKey(key: String): Boolean =
        key == LEGACY_QS_DATA_FIX_KEY ||
            key == DE_PROVISIONAL_SEED_KEY ||
            key == LAST_RESET_BOOT_COUNT_KEY

    private fun initDefaultsIfNeeded() {
        synchronized(writeLock) {
            val ce = getCePrefsOrNull()
            if (ce == null) {
                // Direct Boot (locked): never touch CE storage; provisionally seed DE only so unlock can preserve CE.
                if (!dePrefs.contains(PreferenceKeys.ENABLE_NETWORK_TRAFFIC)) {
                    val rev = nextRevision()
                    dePrefs.edit(commit = true) {
                        PreferenceDefaults.SEED_DEFAULTS.forEach { (k, v) -> writeIntoEditor(this, k, v) }
                        putBoolean(DE_PROVISIONAL_SEED_KEY, true)
                        putLong(PreferenceKeys.PREFS_REVISION, rev)
                    }
                    syncRemotePrefs()
                } else {
                    val needsRevision = !dePrefs.contains(PreferenceKeys.PREFS_REVISION)
                    if (needsRevision || dePrefs.contains(LEGACY_QS_DATA_FIX_KEY)) {
                        val rev = if (needsRevision) nextRevision() else currentRevision()
                        dePrefs.edit(commit = true) {
                            remove(LEGACY_QS_DATA_FIX_KEY)
                            if (needsRevision) putLong(PreferenceKeys.PREFS_REVISION, rev)
                        }
                    }
                }
            } else {
                reconcileCeStorageLocked()
            }
        }
        syncAllAsync()
    }

    private fun isUserUnlocked(): Boolean {
        return runCatching {
            val um = context.getSystemService(UserManager::class.java)
            um?.isUserUnlocked ?: true
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to query UserManager.isUserUnlocked: ${e.message}")
        }.getOrDefault(false)
    }

    private fun getCePrefsOrNull(): SharedPreferences? {
        cachedCePrefs?.let { return it }
        if (!isUserUnlocked()) return null
        return runCatching {
            context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "CE SharedPreferences unavailable yet: ${e.message}")
        }.getOrNull()?.also { cachedCePrefs = it }
    }

    private fun nextRevision(): Long {
        val deRev = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)
        val ceRev = getCePrefsOrNull()?.getLong(PreferenceKeys.PREFS_REVISION, 0L) ?: 0L
        val current = maxOf(deRev, ceRev)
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
        internal const val DE_PROVISIONAL_SEED_KEY = "_de_provisional_seed"
        internal const val LAST_RESET_BOOT_COUNT_KEY = "_last_reset_boot_count"

        @Volatile private var instance: SettingsRepository? = null

        private val syncExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "PXTK_SettingsSync").apply { isDaemon = true }
        }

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
