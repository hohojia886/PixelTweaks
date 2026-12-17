package io.github.hohojia886.pixeltweaks.core.ipc

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.net.toUri
import io.github.hohojia886.pixeltweaks.core.config.PrefValueType
import io.github.hohojia886.pixeltweaks.core.config.PreferenceDefaults
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Dispatches explicit package-targeted configuration and action broadcasts to hooked processes.
 *
 * Targeting each known scope package explicitly avoids Android's background implicit broadcast
 * restrictions while ensuring SystemUI receives a single `SETTINGS_SYNC` intent instead of duplicates.
 */
object BroadcastSender {

    private const val TAG = "Ipc"
    private const val FLAG_RECEIVER_INCLUDE_BACKGROUND = 0x01000000

    /**
     * Broadcasts all active settings from [prefs] explicitly to every target scope package.
     * Sensitive `EXPECTED_PASS_LEN` data is attached strictly to SystemUI.
     *
     * @param context Host [Context] used to send broadcasts and query DE fallback if needed.
     * @param prefs Source [SharedPreferences] holding current settings.
     */
    @SuppressLint("WrongConstant")
    fun syncAllSettings(context: Context, prefs: SharedPreferences) {
        val expectedPassLen = prefs.getInt(PreferenceKeys.EXPECTED_PASS_LEN, -1).let { inMemoryLen ->
            if (inMemoryLen > 0) inMemoryLen else runCatching {
                val bundle = context.contentResolver.call(IpcContract.PROVIDER_URI.toUri(), "get", null, null)
                bundle?.getInt(PreferenceKeys.EXPECTED_PASS_LEN, -1) ?: -1
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Unable to query DE provider for expected_pass_len: ${e.message}")
            }.getOrDefault(-1)
        }

        val baseIntent = Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
            PreferenceDefaults.ALL_SYNC_KEYS.forEach { key ->
                if (key == PreferenceKeys.EXPECTED_PASS_LEN) return@forEach
                when (PreferenceDefaults.valueTypeOf(key)) {
                    PrefValueType.BOOLEAN -> putExtra(key, prefs.getBoolean(key, PreferenceDefaults.defaultBoolean(key)))
                    PrefValueType.INT -> putExtra(key, prefs.getInt(key, PreferenceDefaults.defaultInt(key)))
                    PrefValueType.FLOAT -> putExtra(key, prefs.getFloat(key, PreferenceDefaults.defaultFloat(key)))
                    PrefValueType.LONG -> putExtra(key, prefs.getLong(key, PreferenceDefaults.defaultLong(key)))
                    PrefValueType.STRING -> putExtra(key, prefs.getString(key, PreferenceDefaults.defaultString(key)) ?: "")
                    null -> Unit
                }
            }
            addFlags(FLAG_RECEIVER_INCLUDE_BACKGROUND)
        }

        val options = IpcContract.makeBroadcastOptions()
        IpcContract.TARGET_BROADCAST_PACKAGES.forEach { targetPkg ->
            val targeted = Intent(baseIntent).apply {
                setPackage(targetPkg)
                if (targetPkg == IpcContract.SYSTEMUI_PACKAGE && expectedPassLen > 0) {
                    putExtra(PreferenceKeys.EXPECTED_PASS_LEN, expectedPassLen)
                }
            }
            runCatching {
                context.sendBroadcast(targeted, null, options)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed to broadcast SETTINGS_SYNC to $targetPkg", e)
            }
        }
    }

    /**
     * Broadcasts a single preference update to relevant hooked scope packages.
     * `EXPECTED_PASS_LEN` is scoped strictly to SystemUI; all other keys target every scope package.
     *
     * @param context Host [Context] used to send broadcasts.
     * @param key Updated key identifier from [PreferenceKeys].
     * @param value Updated primitive value (`Boolean`, `Int`, `Float`, `Long`, `String`).
     * @param revision Current monotonic preference revision to help hooks detect stale sources.
     */
    @SuppressLint("WrongConstant")
    fun sendUpdateBroadcast(context: Context, key: String, value: Any, revision: Long = 0L) {
        val baseIntent = Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
            putExtra(PreferenceKeys.EXTRA_KEY, key)
            when (value) {
                is Boolean -> putExtra(PreferenceKeys.EXTRA_VALUE, value)
                is Int -> putExtra(PreferenceKeys.EXTRA_VALUE, value)
                is Float -> putExtra(PreferenceKeys.EXTRA_VALUE, value)
                is Long -> putExtra(PreferenceKeys.EXTRA_VALUE, value)
                is String -> putExtra(PreferenceKeys.EXTRA_VALUE, value)
            }
            if (revision > 0L) {
                putExtra(PreferenceKeys.PREFS_REVISION, revision)
            }
            addFlags(FLAG_RECEIVER_INCLUDE_BACKGROUND)
        }

        val options = IpcContract.makeBroadcastOptions()
        val targets = if (key == PreferenceKeys.EXPECTED_PASS_LEN) {
            listOf(IpcContract.SYSTEMUI_PACKAGE)
        } else {
            IpcContract.TARGET_BROADCAST_PACKAGES
        }

        targets.forEach { targetPkg ->
            val targeted = Intent(baseIntent).apply { setPackage(targetPkg) }
            runCatching {
                context.sendBroadcast(targeted, null, options)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed to broadcast SETTING_CHANGED($key) to $targetPkg", e)
            }
        }
    }

    /**
     * Sends a high-priority foreground sleep request broadcast explicitly to SystemUI.
     *
     * @param context Launcher [Context] dispatching the sleep gesture request.
     */
    @SuppressLint("WrongConstant")
    fun sendSleepRequest(context: Context) {
        val intent = Intent(IpcContract.ACTION_REQUEST_SLEEP).apply {
            addFlags(Intent.FLAG_RECEIVER_FOREGROUND or FLAG_RECEIVER_INCLUDE_BACKGROUND)
            setPackage(IpcContract.SYSTEMUI_PACKAGE)
        }
        runCatching {
            context.sendBroadcast(intent, null, IpcContract.makeBroadcastOptions())
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to broadcast ACTION_REQUEST_SLEEP to SystemUI", e)
        }
    }
}
