package io.github.hohojia886.pixeltweaks.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import androidx.core.content.edit
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Direct-Boot-aware [ContentProvider] exposing Device-Protected (DE) preferences for
 * pre-unlock reads and strictly allow-listed external writes from verified system components.
 */
class RemotePrefProvider : ContentProvider() {

    private enum class CallerRole {
        MODULE,
        ROOT_OR_SYSTEM,
        VERIFIED_SYSTEM_UI,
        VERIFIED_LAUNCHER,
        UNTRUSTED,
    }

    companion object {
        private const val TAG = "Security"

        private val ALLOWED_EXTERNAL_WRITE_KEYS = setOf(
            PreferenceKeys.EXPECTED_PASS_LEN,
            PreferenceKeys.IS_FIRST_UNLOCK_DONE,
        )

        /** Validates external non-module writes against the strict key and type/range policy. */
        internal fun isValidExternalWrite(key: String, value: Any?): Boolean {
            return when (key) {
                PreferenceKeys.EXPECTED_PASS_LEN -> value is Int && value in 4..16
                PreferenceKeys.IS_FIRST_UNLOCK_DONE -> value is Boolean
                else -> false
            }
        }
    }

    override fun onCreate(): Boolean = true

    /**
     * Handles incoming `get` and `put` calls against DE storage with role-based UID/system-flag access control.
     *
     * @param method `"get"` to read DE preferences, or `"put"` to write entries from [extras].
     * @param arg Unused optional argument.
     * @param extras Key-value payload supplied for `"put"` calls.
     * @return Result [Bundle], or null if caller UID is unauthorized or method is unsupported.
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        val callingAppId = callingUid % 100000
        val role = resolveCallerRole(callingUid, callingAppId)

        if (method == "put") {
            return when (role) {
                CallerRole.MODULE -> {
                    Logger.d(TAG, "Sync", "Allowed MODULE WRITE from UID: $callingUid")
                    handlePut(extras, filterKeys = false)
                }
                CallerRole.ROOT_OR_SYSTEM, CallerRole.VERIFIED_SYSTEM_UI -> {
                    Logger.d(TAG, "Sync", "Allowed TRUSTED EXTERNAL WRITE from UID: $callingUid (role=$role)")
                    handlePut(extras, filterKeys = true)
                }
                else -> {
                    Logger.e(TAG, "Blocked", "Unauthorized WRITE from UID: $callingUid (AppId: $callingAppId, role=$role)")
                    null
                }
            }
        }

        if (method == "get") {
            return when (role) {
                CallerRole.MODULE, CallerRole.VERIFIED_SYSTEM_UI -> handleGet(includeSensitive = true)
                CallerRole.ROOT_OR_SYSTEM, CallerRole.VERIFIED_LAUNCHER -> handleGet(includeSensitive = false)
                CallerRole.UNTRUSTED -> {
                    Logger.e(TAG, "Blocked", "Unauthorized READ from UID: $callingUid (AppId: $callingAppId)")
                    null
                }
            }
        }

        return null
    }

    private fun resolveCallerRole(callingUid: Int, callingAppId: Int): CallerRole {
        if (callingUid < 0) return CallerRole.UNTRUSTED
        val moduleAppId = Process.myUid() % 100000
        if (callingAppId == moduleAppId) return CallerRole.MODULE
        if (callingAppId == 0 || callingAppId == 1000) return CallerRole.ROOT_OR_SYSTEM

        val pm = context?.packageManager ?: return CallerRole.UNTRUSTED
        val pkgs = runCatching { pm.getPackagesForUid(callingUid) }
            .onFailure { e -> Logger.e(TAG, "Error", "getPackagesForUid failed for UID $callingUid", e) }
            .getOrNull() ?: return CallerRole.UNTRUSTED

        if (pkgs.any { it == IpcContract.SYSTEMUI_PACKAGE && IpcContract.isVerifiedSystemPackage(pm, it) }) {
            return CallerRole.VERIFIED_SYSTEM_UI
        }
        if (pkgs.any { it in IpcContract.LAUNCHER_PACKAGES && IpcContract.isVerifiedSystemPackage(pm, it) }) {
            return CallerRole.VERIFIED_LAUNCHER
        }
        return CallerRole.UNTRUSTED
    }

    private fun handleGet(includeSensitive: Boolean): Bundle {
        val ctx = context?.createDeviceProtectedStorageContext() ?: return Bundle()
        val prefs = ctx.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        val bundle = Bundle()

        prefs.all.forEach { (key, value) ->
            if (!includeSensitive && key == PreferenceKeys.EXPECTED_PASS_LEN) return@forEach
            when (value) {
                is Boolean -> bundle.putBoolean(key, value)
                is Int -> bundle.putInt(key, value)
                is Float -> bundle.putFloat(key, value)
                is Long -> bundle.putLong(key, value)
                is String -> bundle.putString(key, value)
            }
        }
        return bundle
    }

    @Suppress("DEPRECATION")
    private fun handlePut(extras: Bundle?, filterKeys: Boolean): Bundle {
        val ctx = context?.createDeviceProtectedStorageContext() ?: return Bundle()
        val prefs = ctx.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)

        var wroteAny = false
        val hasExplicitRevision = extras?.containsKey(PreferenceKeys.PREFS_REVISION) == true
        prefs.edit(commit = true) {
            extras?.keySet()?.forEach { key ->
                val value = extras.get(key)
                if (!filterKeys) {
                    when (value) {
                        is Boolean -> { putBoolean(key, value); wroteAny = true }
                        is Int -> { putInt(key, value); wroteAny = true }
                        is Float -> { putFloat(key, value); wroteAny = true }
                        is Long -> { putLong(key, value); wroteAny = true }
                        is String -> { putString(key, value); wroteAny = true }
                    }
                } else if (key in ALLOWED_EXTERNAL_WRITE_KEYS && isValidExternalWrite(key, value)) {
                    when (value) {
                        is Boolean -> { putBoolean(key, value); wroteAny = true }
                        is Int -> { putInt(key, value); wroteAny = true }
                    }
                } else {
                    Logger.e(TAG, "Blocked", "Blocked external write to key=$key with value=$value")
                }
            }
            if (wroteAny && !hasExplicitRevision) {
                val nextRev = maxOf(
                    prefs.getLong(PreferenceKeys.PREFS_REVISION, 0L) + 1L,
                    System.currentTimeMillis(),
                )
                putLong(PreferenceKeys.PREFS_REVISION, nextRev)
            }
        }
        return Bundle().apply { putBoolean("success", true) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
