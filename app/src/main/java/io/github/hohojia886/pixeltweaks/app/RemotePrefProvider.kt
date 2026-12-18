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
import java.util.concurrent.ConcurrentHashMap

/**
 * Direct-Boot-aware [ContentProvider] exposing Device-Protected (DE) preferences for
 * pre-unlock reads and strictly allow-listed external writes from trusted system components.
 */
class RemotePrefProvider : ContentProvider() {

    private val trustedAppIds = ConcurrentHashMap.newKeySet<Int>()

    companion object {
        private const val TAG = "Security"

        private val ALLOWED_EXTERNAL_WRITE_KEYS = setOf(
            PreferenceKeys.EXPECTED_PASS_LEN,
            PreferenceKeys.IS_FIRST_UNLOCK_DONE,
        )

        private val TRUSTED_PACKAGES = setOf(
            IpcContract.SYSTEMUI_PACKAGE,
            "com.google.android.apps.nexuslauncher",
            "com.google.android.launcher",
            "com.android.launcher3",
            "android",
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
     * Handles incoming `get` and `put` calls against DE storage with UID-based access control.
     *
     * @param method `"get"` to read all DE preferences, or `"put"` to write entries from [extras].
     * @param arg Unused optional argument.
     * @param extras Key-value payload supplied for `"put"` calls.
     * @return Result [Bundle], or null if caller UID is unauthorized or method is unsupported.
     */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        val callingAppId = callingUid % 100000
        val moduleAppId = Process.myUid() % 100000

        val isModule = callingAppId == moduleAppId
        val isTrusted = isCallerTrusted(callingUid)

        if (method == "put") {
            if (isModule) {
                Logger.d(TAG, "Sync", "Allowed MODULE WRITE from UID: $callingUid")
                return handlePut(extras, filterKeys = false)
            }
            if (isTrusted) {
                Logger.d(TAG, "Sync", "Allowed TRUSTED EXTERNAL WRITE from UID: $callingUid (AppId: $callingAppId)")
                return handlePut(extras, filterKeys = true)
            }

            Logger.e(TAG, "Blocked", "Unauthorized WRITE from UID: $callingUid (AppId: $callingAppId)")
            return null
        }

        if (method == "get") {
            if (isModule || isTrusted || callingAppId < 1000) {
                return handleGet()
            }
            Logger.e(TAG, "Blocked", "Unauthorized READ from UID: $callingUid (AppId: $callingAppId)")
            return null
        }

        return null
    }

    private fun updateTrustedAppIds() {
        val ctx = context ?: return
        val pm = ctx.packageManager ?: return
        TRUSTED_PACKAGES.forEach { pkg ->
            if (pkg == "android") return@forEach
            runCatching {
                pm.getPackageInfo(pkg, 0).applicationInfo?.uid?.let { uid ->
                    trustedAppIds.add(uid % 100000)
                }
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Trusted package absent on device ($pkg): ${e.message}")
            }
        }
    }

    private fun isCallerTrusted(callingUid: Int): Boolean {
        val callingAppId = callingUid % 100000
        val moduleAppId = Process.myUid() % 100000

        if (callingAppId == 0 || callingAppId == 1000 || callingAppId == moduleAppId) {
            return true
        }
        if (trustedAppIds.contains(callingAppId)) {
            return true
        }

        val ctx = context ?: return false
        val pm = ctx.packageManager ?: return false
        val pkgs = runCatching { pm.getPackagesForUid(callingUid) }
            .onFailure { e -> Logger.e(TAG, "Error", "getPackagesForUid failed for UID $callingUid", e) }
            .getOrNull()
        if (pkgs != null && pkgs.any { it in TRUSTED_PACKAGES }) {
            trustedAppIds.add(callingAppId)
            return true
        }

        updateTrustedAppIds()
        return trustedAppIds.contains(callingAppId)
    }

    private fun handleGet(): Bundle {
        val ctx = context?.createDeviceProtectedStorageContext() ?: return Bundle()
        val prefs = ctx.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        val bundle = Bundle()

        prefs.all.forEach { (key, value) ->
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
