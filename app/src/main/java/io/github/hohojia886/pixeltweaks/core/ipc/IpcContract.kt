@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DEPRECATION")

package io.github.hohojia886.pixeltweaks.core.ipc

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Process
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Shared IPC constants, UID verification, BroadcastOptions helpers, and secure receiver registration.
 */
object IpcContract {

    const val PACKAGE_NAME = "io.github.hohojia886.pixeltweaks"
    const val PREF_NAME = "io.github.hohojia886.pixeltweaks"
    const val PROVIDER_AUTHORITY = "io.github.hohojia886.pixeltweaks"
    const val PROVIDER_URI = "content://io.github.hohojia886.pixeltweaks"

    const val ACTION_SETTING_CHANGED = "io.github.hohojia886.pixeltweaks.SETTING_CHANGED"
    const val ACTION_SETTINGS_SYNC = "io.github.hohojia886.pixeltweaks.SETTINGS_SYNC"
    const val ACTION_REQUEST_SLEEP = "io.github.hohojia886.pixeltweaks.REQUEST_SLEEP"

    const val SYSTEMUI_PACKAGE = "com.android.systemui"
    val LAUNCHER_PACKAGES = setOf(
        "com.google.android.apps.nexuslauncher",
        "com.google.android.launcher",
        "com.android.launcher3",
    )

    /** Explicit target packages for configuration broadcasts so delivery avoids background implicit limits. */
    val TARGET_BROADCAST_PACKAGES = setOf(
        SYSTEMUI_PACKAGE,
        "com.google.android.apps.nexuslauncher",
        "com.google.android.launcher",
        "com.android.launcher3",
        "android",
    )

    private val TRUSTED_BROADCAST_PACKAGES = setOf(
        PACKAGE_NAME,
        SYSTEMUI_PACKAGE,
        "com.google.android.apps.nexuslauncher",
        "com.google.android.launcher",
        "com.android.launcher3",
        "android",
    )

    private const val TAG = "Ipc"

    @Volatile private var cachedModulePkgAppId = -1

    /**
     * Creates BroadcastOptions with `isShareIdentityEnabled = true` so receivers on Android 14+
     * can verify the real sender UID across processes.
     *
     * @return Configured [Bundle] for `Context.sendBroadcast(intent, null, options)`.
     */
    fun makeBroadcastOptions(): Bundle {
        return BroadcastOptions.makeBasic().apply {
            isShareIdentityEnabled = true
        }.toBundle()
    }

    /**
     * Resolves the real sender UID of an incoming broadcast inside [BroadcastReceiver.onReceive].
     *
     * @param receiver Active [BroadcastReceiver] receiving an intent.
     * @return Sender UID integer, or -1 if identity sharing was absent or lookup failed.
     */
    fun resolveSenderUid(receiver: BroadcastReceiver): Int {
        // 1. Public Android 14+ getSentFromUid() API
        runCatching {
            val method = receiver.javaClass.getMethod("getSentFromUid")
            val uid = method.invoke(receiver) as Int
            if (uid > 0) return uid
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "getSentFromUid unavailable: ${e.javaClass.simpleName}")
        }

        // 2. Hidden framework BroadcastReceiver#getSendingUid() fallback
        runCatching {
            val method = BroadcastReceiver::class.java.getDeclaredMethod("getSendingUid")
            method.isAccessible = true
            val uid = method.invoke(receiver) as Int
            if (uid > 0) return uid
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "getSendingUid unavailable: ${e.javaClass.simpleName}")
        }

        return -1
    }

    /**
     * Resolves and caches the module application's App ID (`uid % 100000`).
     */
    private fun getModulePackageAppId(context: Context): Int {
        if (cachedModulePkgAppId > 0) return cachedModulePkgAppId
        val appId = runCatching {
            context.packageManager.getPackageInfo(PACKAGE_NAME, 0)?.applicationInfo?.uid?.rem(100000)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "PackageManager lookup for module AppId deferred: ${e.message}")
        }.getOrNull() ?: -1

        if (appId > 0) {
            cachedModulePkgAppId = appId
        }
        return cachedModulePkgAppId
    }

    /**
     * Verifies whether an incoming IPC broadcast [senderUid] belongs to root, system_server,
     * the same process, the PixelTweaks app, or a trusted system/launcher package.
     *
     * @param context Context used for [android.content.pm.PackageManager] UID queries.
     * @param senderUid Sender UID returned by [resolveSenderUid].
     * @param moduleUid Optional module UID supplied by `XposedModule.getModuleApplicationInfo()`.
     * @return True if the sender process is authorized; false otherwise.
     */
    fun isSenderTrusted(context: Context, senderUid: Int, moduleUid: Int = -1): Boolean {
        if (senderUid <= 0) return false
        val senderAppId = senderUid % 100000
        val myAppId = Process.myUid() % 100000
        val moduleAppId = if (moduleUid > 0) moduleUid % 100000 else -1

        if (senderAppId == 0 ||
            senderAppId == 1000 ||
            senderAppId == myAppId ||
            (moduleAppId > 0 && senderAppId == moduleAppId)
        ) {
            return true
        }

        val pkgAppId = getModulePackageAppId(context)
        if (pkgAppId > 0 && senderAppId == pkgAppId) {
            return true
        }

        val pm = context.packageManager ?: return false
        val pkgs = runCatching { pm.getPackagesForUid(senderUid) }
            .onFailure { e -> Logger.e(TAG, "Error", "Failed getPackagesForUid($senderUid)", e) }
            .getOrNull()
        return pkgs != null && pkgs.any { it in TRUSTED_BROADCAST_PACKAGES }
    }

    /**
     * Registers a process-level settings IPC broadcast receiver protected by [isSenderTrusted].
     *
     * @param context Target process [Context] (prefers Application Context).
     * @param moduleUid Module package UID, or -1 if unavailable at registration time.
     * @param onVerifiedBroadcast Callback invoked when a verified IPC intent arrives.
     * @return True if registration succeeded; false if registration threw an exception.
     */
    fun registerSecureReceiver(
        context: Context,
        moduleUid: Int,
        onVerifiedBroadcast: (intent: Intent) -> Unit,
    ): Boolean {
        return runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_SETTING_CHANGED)
                addAction(ACTION_SETTINGS_SYNC)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val senderUid = resolveSenderUid(this)
                    val senderAppId = if (senderUid > 0) senderUid % 100000 else -1
                    val isTrusted = isSenderTrusted(ctx, senderUid, moduleUid)

                    Logger.d(TAG, "Sync", "Broadcast action=${intent.action}, senderUid=$senderUid (AppId=$senderAppId), trusted=$isTrusted")

                    if (isTrusted) {
                        onVerifiedBroadcast(intent)
                    } else {
                        Logger.e(TAG, "Blocked", "Unauthorized broadcast from UID=$senderUid (AppId=$senderAppId)")
                    }
                }
            }
            val targetContext = context.applicationContext ?: context
            targetContext.registerReceiver(receiver, filter, null, null, Context.RECEIVER_EXPORTED)
            true
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to register secure IPC receiver", e)
        }.getOrDefault(false)
    }

    /**
     * Registers a dedicated foreground sleep-request receiver inside SystemUI protected by [isSenderTrusted].
     *
     * @param context SystemUI application [Context].
     * @param moduleUid Module package UID.
     * @param onReceive Callback invoked when an authorized launcher sleep request arrives.
     * @return True if registration succeeded; false otherwise.
     */
    fun registerSleepReceiver(
        context: Context,
        moduleUid: Int,
        onReceive: () -> Unit,
    ): Boolean {
        return runCatching {
            val filter = IntentFilter(ACTION_REQUEST_SLEEP)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val senderUid = resolveSenderUid(this)
                    val senderAppId = if (senderUid > 0) senderUid % 100000 else -1
                    val isTrusted = isSenderTrusted(ctx, senderUid, moduleUid)

                    Logger.d("DT2S", "Running", "Sleep broadcast senderUid=$senderUid (AppId=$senderAppId), trusted=$isTrusted")

                    if (isTrusted) {
                        onReceive()
                    } else {
                        Logger.e("Security", "Blocked", "Unauthorized sleep request from UID=$senderUid (AppId=$senderAppId)")
                    }
                }
            }
            val targetContext = context.applicationContext ?: context
            targetContext.registerReceiver(receiver, filter, null, null, Context.RECEIVER_EXPORTED)
            true
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to register sleep broadcast receiver", e)
        }.getOrDefault(false)
    }

    /** Clears cached module AppId for unit test isolation. */
    internal fun resetForTest() {
        cachedModulePkgAppId = -1
    }
}
