@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DEPRECATION")

package io.github.hohojia886.pixeltweaks.core.ipc

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
    const val ACTION_REQUEST_HEALTH_REPORT = "io.github.hohojia886.pixeltweaks.REQUEST_HEALTH_REPORT"
    const val ACTION_HEALTH_REPORT = "io.github.hohojia886.pixeltweaks.HEALTH_REPORT"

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

    private const val TAG = "Ipc"

    @Volatile private var cachedModulePkgAppId = -1
    @Volatile internal var senderUidResolverForTest: ((BroadcastReceiver) -> Int)? = null

    /**
     * Verifies whether [packageName] is installed as a system or updated-system package.
     * Prevents unprivileged third-party APKs installed under vacant launcher names from spoofing system identity.
     */
    internal fun isVerifiedSystemPackage(pm: PackageManager, packageName: String): Boolean = runCatching {
        val appInfo = pm.getPackageInfo(packageName, 0)?.applicationInfo ?: return@runCatching false
        (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    }.onFailure { e ->
        Logger.d(TAG, "Probe", "System flag lookup failed for $packageName: ${e.message}")
    }.getOrDefault(false)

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
     * @return Sender UID integer (`>= 0`), or -1 if identity sharing was absent or lookup failed.
     */
    fun resolveSenderUid(receiver: BroadcastReceiver): Int {
        senderUidResolverForTest?.let { return it(receiver) }

        // 1. Public Android 14+ sentFromUid property
        runCatching {
            val uid = receiver.sentFromUid
            if (uid >= 0) return uid
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "getSentFromUid unavailable: ${e.javaClass.simpleName}")
        }

        // 2. Hidden framework BroadcastReceiver#getSendingUid() fallback
        runCatching {
            val method = BroadcastReceiver::class.java.getDeclaredMethod("getSendingUid")
            method.isAccessible = true
            val uid = method.invoke(receiver) as Int
            if (uid >= 0) return uid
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
     * the same process, the PixelTweaks app, or (only when [allowLaunchers] is true) a verified
     * system SystemUI/launcher package.
     *
     * @param context Context used for [PackageManager] UID queries.
     * @param senderUid Sender UID returned by [resolveSenderUid].
     * @param moduleUid Optional module UID supplied by `XposedModule.getModuleApplicationInfo()`.
     * @param allowLaunchers True only for sleep requests originating from verified system launchers.
     * @return True if the sender process is authorized; false otherwise.
     */
    fun isSenderTrusted(
        context: Context,
        senderUid: Int,
        moduleUid: Int = -1,
        allowLaunchers: Boolean = false,
    ): Boolean {
        if (senderUid < 0) return false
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

        if (!allowLaunchers) return false

        val pm = context.packageManager ?: return false
        val pkgs = runCatching { pm.getPackagesForUid(senderUid) }
            .onFailure { e -> Logger.e(TAG, "Error", "Failed getPackagesForUid($senderUid)", e) }
            .getOrNull() ?: return false
        return pkgs.any { pkg ->
            (pkg in LAUNCHER_PACKAGES || pkg == SYSTEMUI_PACKAGE) && isVerifiedSystemPackage(pm, pkg)
        }
    }

    /**
     * Registers a process-level settings IPC broadcast receiver protected by [isSenderTrusted].
     * Launchers are intentionally excluded from updating settings across processes.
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
        onHealthReportRequested: ((senderUid: Int) -> Unit)? = null,
    ): Boolean {
        return runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_SETTING_CHANGED)
                addAction(ACTION_SETTINGS_SYNC)
                if (onHealthReportRequested != null) {
                    addAction(ACTION_REQUEST_HEALTH_REPORT)
                }
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val senderUid = resolveSenderUid(this)
                    val senderAppId = if (senderUid >= 0) senderUid % 100000 else -1
                    val isTrusted = isSenderTrusted(ctx, senderUid, moduleUid, allowLaunchers = false)

                    Logger.d(TAG, "Sync", "Broadcast action=${intent.action}, senderUid=$senderUid (AppId=$senderAppId), trusted=$isTrusted")

                    if (isTrusted) {
                        if (intent.action == ACTION_REQUEST_HEALTH_REPORT) {
                            onHealthReportRequested?.invoke(senderUid)
                        } else {
                            onVerifiedBroadcast(intent)
                        }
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
     * Registers a receiver on the caller's [context] (not `applicationContext`) for hook health
     * reports so Activities can unregister the exact same context in `onDestroy`.
     */
    fun registerHealthReportReceiver(
        context: Context,
        onReport: (ProcessHealthReport) -> Unit,
    ): BroadcastReceiver? {
        return runCatching {
            val filter = IntentFilter(ACTION_HEALTH_REPORT)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val senderUid = resolveSenderUid(this)
                    val senderAppId = if (senderUid >= 0) senderUid % 100000 else -1
                    val isTrusted = isSenderTrusted(ctx, senderUid, moduleUid = -1, allowLaunchers = true)
                    if (isTrusted) {
                        HookHealthReport.readFromIntent(intent)?.let(onReport)
                    } else {
                        Logger.e(TAG, "Blocked", "Unauthorized health report from UID=$senderUid (AppId=$senderAppId)")
                    }
                }
            }
            context.registerReceiver(receiver, filter, null, null, Context.RECEIVER_EXPORTED)
            receiver
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed to register health report receiver", e)
        }.getOrNull()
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
                    val senderAppId = if (senderUid >= 0) senderUid % 100000 else -1
                    val isTrusted = isSenderTrusted(ctx, senderUid, moduleUid, allowLaunchers = true)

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

    /** Clears cached module AppId and test overrides for unit test isolation. */
    internal fun resetForTest() {
        cachedModulePkgAppId = -1
        senderUidResolverForTest = null
    }
}
