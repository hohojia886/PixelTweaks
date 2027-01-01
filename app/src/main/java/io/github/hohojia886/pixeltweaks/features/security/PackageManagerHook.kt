@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "RedundantStringInterpolation", "AnInterpolationPrefixCanSimplifyTheString")

package io.github.hohojia886.pixeltweaks.features.security

import android.os.IBinder
import android.os.SystemClock
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages time-limited security policy bypasses and Tablet Mode display density inside `system_server`.
 *
 * Provides temporary 3-minute active windows for App Version Downgrade (injecting `installFlags` `0x82`)
 * and scoped Package Signature Verification Bypass during active app installations.
 */
object PackageManagerHook : FeatureHook {

    override val name = "PackageManager"
    override val targets = setOf(ProcessTarget.SYSTEM_SERVER)

    private const val TAG = "Security"
    private const val TIMEOUT_MS = 3 * 60 * 1000L
    private const val ACTIVE_INSTALL_WINDOW_MS = 60 * 1000L

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ALLOW_DOWNGRADE,
        PreferenceKeys.BYPASS_SIGNATURE,
        PreferenceKeys.DOWNGRADE_TIMESTAMP,
        PreferenceKeys.SIGNATURE_TIMESTAMP,
        PreferenceKeys.ENABLE_TABLET_MODE,
    )

    @Volatile internal var isDowngradeEnabled = false
    @Volatile internal var isSignatureBypassEnabled = false

    @Volatile internal var downgradeTimestamp = 0L
    @Volatile internal var signatureTimestamp = 0L
    @Volatile internal var downgradeElapsedAnchorMs = 0L
    @Volatile internal var signatureElapsedAnchorMs = 0L
    @Volatile private var lastInstallSessionTime = 0L
    private val activeInstallSessions = ConcurrentHashMap<Int, Long>()
    @Volatile private var isHooked = false
    @Volatile private var lastSignatureActiveState = false
    @Volatile private var cachedInstallFlagsField: java.lang.reflect.Field? = null

    private val installVerificationDepth = ThreadLocal.withInitial { 0 }
    private val installSuspensionDepth = ThreadLocal.withInitial { 0 }

    /**
     * Installs PackageManager policy bypass hooks inside `system_server` and subscribes to [ModuleSettings].
     *
     * @param ctx Active SystemServer [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (isHooked) return
        isHooked = true

        applySettingsSnapshot(ctx.settings)
        applyHijacks(ctx.module, ctx.classLoader)

        ctx.settings.observe(WATCHED_KEYS) { event ->
            val wasDowngrade = isDowngradeEnabled
            val wasSignature = isSignatureBypassEnabled
            applySettingsSnapshot(ctx.settings)

            if (!event.isFullSync && PreferenceKeys.ALLOW_DOWNGRADE in event.changedKeys) {
                if (isDowngradeEnabled) {
                    downgradeTimestamp = maxOf(ctx.settings.getLong(PreferenceKeys.DOWNGRADE_TIMESTAMP), System.currentTimeMillis())
                    downgradeElapsedAnchorMs = anchorMonotonicStart(downgradeTimestamp)
                } else {
                    downgradeTimestamp = 0L
                    downgradeElapsedAnchorMs = 0L
                }
                Logger.d(TAG, "Sync", "Setting [allow_downgrade] updated to $isDowngradeEnabled")
            }

            if (PreferenceKeys.BYPASS_SIGNATURE in event.changedKeys && !event.isFullSync) {
                if (isSignatureBypassEnabled) {
                    signatureTimestamp = maxOf(ctx.settings.getLong(PreferenceKeys.SIGNATURE_TIMESTAMP), System.currentTimeMillis())
                    signatureElapsedAnchorMs = anchorMonotonicStart(signatureTimestamp)
                } else {
                    signatureTimestamp = 0L
                    signatureElapsedAnchorMs = 0L
                    lastInstallSessionTime = 0L
                    lastSignatureActiveState = false
                    activeInstallSessions.clear()
                }
                Logger.d(TAG, "Sync", "Setting [bypass_signature] updated to $isSignatureBypassEnabled")
            }

            if (PreferenceKeys.ENABLE_TABLET_MODE in event.changedKeys) {
                val requestedTablet = ctx.settings.getBoolean(PreferenceKeys.ENABLE_TABLET_MODE)
                val sysCtx = ProcessRuntime.currentContext ?: ProcessRuntime.getSystemContextFallback(ctx.classLoader)
                if (sysCtx != null) {
                    TabletModeDpiController.applyIfNeeded(sysCtx, isFullSync = event.isFullSync, requested = requestedTablet)
                }
            }

            if (wasDowngrade != isDowngradeEnabled || wasSignature != isSignatureBypassEnabled) {
                Logger.d(TAG, "Sync", "Security bypass state: DG=$isDowngradeEnabled, Sig=$isSignatureBypassEnabled")
            }
        }

        ctx.runtime.onContextReady { sysCtx ->
            applySettingsSnapshot(ctx.settings)
            if (ctx.settings.contains(PreferenceKeys.ENABLE_TABLET_MODE)) {
                val requestedTablet = ctx.settings.getBoolean(PreferenceKeys.ENABLE_TABLET_MODE)
                TabletModeDpiController.applyIfNeeded(sysCtx, isFullSync = true, requested = requestedTablet)
            }
        }

        Logger.i(TAG, "Init", "Successfully initialized Policy Hijack PackageManager")
    }

    /** Updates volatile security bypass flags and timestamps from [settings]. Exposed for tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isDowngradeEnabled = settings.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE)
        isSignatureBypassEnabled = settings.getBoolean(PreferenceKeys.BYPASS_SIGNATURE)
        val newDowngradeTs = settings.getLong(PreferenceKeys.DOWNGRADE_TIMESTAMP)
        val newSignatureTs = settings.getLong(PreferenceKeys.SIGNATURE_TIMESTAMP)

        if (!isDowngradeEnabled) {
            downgradeTimestamp = 0L
            downgradeElapsedAnchorMs = 0L
        } else if (newDowngradeTs > downgradeTimestamp) {
            downgradeTimestamp = newDowngradeTs
            downgradeElapsedAnchorMs = anchorMonotonicStart(newDowngradeTs)
        }

        if (!isSignatureBypassEnabled) {
            signatureTimestamp = 0L
            signatureElapsedAnchorMs = 0L
            lastInstallSessionTime = 0L
            lastSignatureActiveState = false
            activeInstallSessions.clear()
        } else if (newSignatureTs > signatureTimestamp) {
            signatureTimestamp = newSignatureTs
            signatureElapsedAnchorMs = anchorMonotonicStart(newSignatureTs)
        }
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        isHooked = false
        isDowngradeEnabled = false
        isSignatureBypassEnabled = false
        downgradeTimestamp = 0L
        signatureTimestamp = 0L
        downgradeElapsedAnchorMs = 0L
        signatureElapsedAnchorMs = 0L
        lastInstallSessionTime = 0L
        lastSignatureActiveState = false
        cachedInstallFlagsField = null
        activeInstallSessions.clear()
        installVerificationDepth.remove()
        installSuspensionDepth.remove()
        TabletModeDpiController.appliedTabletMode = null
    }

    /**
     * Checks whether a timed bypass feature is enabled and within its 3-minute active window.
     */
    internal fun isFeatureActive(enabled: Boolean, wallTimestampMs: Long): Boolean {
        if (!enabled || wallTimestampMs <= 0L) return false
        val elapsed = System.currentTimeMillis() - wallTimestampMs
        return elapsed in 0L..<TIMEOUT_MS
    }

    /**
     * Evaluates a 3-minute active window using monotonic [SystemClock.elapsedRealtime] when anchored
     * to resist wall-clock jumps, falling back to [isFeatureActive] when no anchor is bound.
     */
    internal fun isFeatureActiveMonotonic(
        enabled: Boolean,
        wallTimestampMs: Long,
        elapsedAnchorMs: Long,
    ): Boolean {
        if (!enabled || elapsedAnchorMs < 0L) return false
        if (elapsedAnchorMs > 0L) {
            val elapsed = SystemClock.elapsedRealtime() - elapsedAnchorMs
            return elapsed in 0L..<TIMEOUT_MS
        }
        return isFeatureActive(enabled, wallTimestampMs)
    }

    private fun anchorMonotonicStart(wallTimestampMs: Long): Long {
        if (wallTimestampMs <= 0L) return 0L
        val wallElapsed = (System.currentTimeMillis() - wallTimestampMs).coerceAtLeast(0L)
        return if (wallElapsed < TIMEOUT_MS) {
            (SystemClock.elapsedRealtime() - wallElapsed).coerceAtLeast(1L)
        } else {
            // Already expired relative to wall clock; force monotonic expiration cleanly.
            -1L
        }
    }

    private fun isDowngradeActiveNow(): Boolean =
        isFeatureActiveMonotonic(isDowngradeEnabled, downgradeTimestamp, downgradeElapsedAnchorMs)

    internal fun isSignatureBypassActiveForInstall(): Boolean {
        if (!isFeatureActiveMonotonic(isSignatureBypassEnabled, signatureTimestamp, signatureElapsedAnchorMs)) {
            if (activeInstallSessions.isNotEmpty()) {
                activeInstallSessions.clear()
            }
            lastInstallSessionTime = 0L
            return false
        }

        val nowRealtime = SystemClock.elapsedRealtime()
        val iterator = activeInstallSessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowRealtime - entry.value > 5 * 60 * 1000L) {
                iterator.remove()
            }
        }

        val hasActiveSession = activeInstallSessions.isNotEmpty()
        val elapsedSinceInstall = nowRealtime - lastInstallSessionTime
        val recentInstall = lastInstallSessionTime > 0L && elapsedSinceInstall in 0L..<ACTIVE_INSTALL_WINDOW_MS
        return hasActiveSession || recentInstall
    }

    /**
     * Determines the appropriate action for forced display density configuration.
     *
     * @param isFullSync True if triggered by a full settings sync; false for an explicit toggle.
     * @param requested Desired state of Tablet Mode from preferences.
     * @param applied Last successfully applied Tablet Mode state in `system_server`, or null if uninitialized.
     * @return `true` to apply tablet DPI, `false` to clear forced DPI, or `null` if unchanged.
     */
    internal fun decideDensityAction(isFullSync: Boolean, requested: Boolean, applied: Boolean?): Boolean? {
        return TabletModeDpiController.decideDensityAction(isFullSync, requested, applied)
    }

    /**
     * Evaluates whether the current thread is actively executing within an install verification boundary
     * and not suspended for post-commit work.
     *
     * @return True if inside install verification; false otherwise.
     */
    internal fun isInInstallVerification(): Boolean =
        (installVerificationDepth.get() ?: 0) > 0 && (installSuspensionDepth.get() ?: 0) == 0

    /**
     * Determines whether signature verification should be spoofed for a given check.
     *
     * @param isBypassActiveForInstall True if the signature bypass toggle is active within its 3-minute timeout.
     * @param inInstallFlow True if the calling thread is inside install verification.
     * @return True if signature checks should pass unconditionally.
     */
    internal fun shouldBypassSignature(isBypassActiveForInstall: Boolean, inInstallFlow: Boolean): Boolean {
        return isBypassActiveForInstall && inInstallFlow
    }

    internal fun enterInstallVerification(): Int {
        val prevDepth = installVerificationDepth.get() ?: 0
        installVerificationDepth.set(prevDepth + 1)
        return prevDepth
    }

    internal fun exitInstallVerification(prevDepth: Int) {
        if (prevDepth <= 0) {
            installVerificationDepth.remove()
        } else {
            installVerificationDepth.set(prevDepth)
        }
    }

    internal fun enterInstallSuspension(): Int {
        val prevDepth = installSuspensionDepth.get() ?: 0
        installSuspensionDepth.set(prevDepth + 1)
        return prevDepth
    }

    internal fun exitInstallSuspension(prevDepth: Int) {
        if (prevDepth <= 0) {
            installSuspensionDepth.remove()
        } else {
            installSuspensionDepth.set(prevDepth)
        }
    }

    /**
     * Scopes an execution block within the install verification boundary using thread-local depth tracking.
     *
     * @param block Execution block inside installer verification.
     * @return Result returned by [block].
     */
    internal inline fun <T> withInstallVerification(block: () -> T): T {
        val prevDepth = enterInstallVerification()
        return try {
            block()
        } finally {
            exitInstallVerification(prevDepth)
        }
    }

    /**
     * Suspends install verification for nested execution blocks (e.g., post-commit permission setup).
     *
     * @param block Execution block where signature bypass must remain suspended.
     * @return Result returned by [block].
     */
    internal inline fun <T> withoutInstallVerification(block: () -> T): T {
        val prevDepth = enterInstallSuspension()
        return try {
            block()
        } finally {
            exitInstallSuspension(prevDepth)
        }
    }

    private fun applyHijacks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(name)
        val realClassLoader = runCatching {
            val smClass = classLoader.loadClass("android.os.ServiceManager")
            val getService = smClass.getDeclaredMethod("getService", String::class.java)
            val binder = getService.invoke(null, "package") as IBinder
            binder.javaClass.classLoader
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to unwrap package binder ClassLoader; using base ClassLoader: ${e.message}")
        }.getOrNull() ?: classLoader

        runCatching {
            val piClass = realClassLoader.loadClass("com.android.server.pm.PackageInstallerService")

            piClass.declaredMethods.filter { it.name == "createSession" && !Modifier.isAbstract(it.modifiers) }.forEach { m ->
                module.hook(m).intercept { chain ->
                    if (!health.isTripped && isDowngradeActiveNow()) {
                        try {
                            val params = chain.args.getOrNull(0)
                            if (params != null) {
                                val f = cachedInstallFlagsField ?: params.javaClass.getDeclaredField("installFlags").apply {
                                    isAccessible = true
                                    cachedInstallFlagsField = this
                                }
                                f.setInt(params, f.getInt(params) or 0x00000082)
                                Logger.i(TAG, "Active", "Injected Downgrade flags (0x82)")
                            }
                            health.recordSuccess()
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#pre")
                        }
                    }

                    val result = chain.proceed()

                    if (!health.isTripped) {
                        try {
                            val sessionId = result as? Int ?: -1
                            if (sessionId > 0 && isFeatureActiveMonotonic(isSignatureBypassEnabled, signatureTimestamp, signatureElapsedAnchorMs)) {
                                val now = SystemClock.elapsedRealtime()
                                lastInstallSessionTime = now
                                activeInstallSessions[sessionId] = now
                                Logger.i(TAG, "Session", "Tracked active install session ID: $sessionId")
                            }
                            health.recordSuccess()
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#post")
                        }
                    }
                    result
                }
            }

            piClass.declaredMethods.filter {
                (it.name == "abandonSession" || it.name == "cleanupSession" || it.name == "destroySession") &&
                    !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookBeforeGuarded(m, health) { chain ->
                    val sessionId = chain.args.getOrNull(0) as? Int ?: -1
                    if (sessionId > 0 && activeInstallSessions.remove(sessionId) != null) {
                        if (activeInstallSessions.isEmpty()) lastInstallSessionTime = 0L
                        Logger.i(TAG, "Session", "Removed install session ID: $sessionId")
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "PackageInstallerService absent in ClassLoader")
            } else {
                Logger.e(TAG, "SectionA", "PackageInstallerService hook failed", e)
            }
        }

        runCatching {
            val sessionClass = realClassLoader.loadClass("com.android.server.pm.PackageInstallerSession")
            sessionClass.declaredMethods.filter {
                (it.name == "dispatchSessionFinished" || it.name == "destroy") &&
                    !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookAfterGuarded(m, health) { chain, _ ->
                    val session = chain.thisObject ?: return@hookAfterGuarded
                    val sessionId = runCatching {
                        val field = session.javaClass.getDeclaredField("sessionId").apply { isAccessible = true }
                        field.getInt(session)
                    }.onFailure { e ->
                        Logger.d(TAG, "Probe", "Session ID field absent during cleanup hook: ${e.message}")
                    }.getOrNull() ?: -1
                    if (sessionId > 0 && activeInstallSessions.remove(sessionId) != null) {
                        if (activeInstallSessions.isEmpty()) lastInstallSessionTime = 0L
                        Logger.i(TAG, "Session", "Cleared completed install session ID: $sessionId")
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "PackageInstallerSession absent in ClassLoader")
            } else {
                Logger.e(TAG, "SectionA", "PackageInstallerSession cleanup hook failed", e)
            }
        }

        runCatching {
            listOf(
                "com.android.server.pm.InstallPackageHelper",
                "com.android.server.pm.PackageManagerServiceUtils",
                "com.android.server.pm.PackageManagerService",
            ).forEach { className ->
                runCatching {
                    val clazz = realClassLoader.loadClass(className) ?: return@runCatching
                    clazz.declaredMethods.filter {
                        it.name == "checkDowngrade" || it.name == "isDowngradePermitted"
                    }.forEach { m ->
                        module.hookInterceptGuarded(m, health) {
                            if (isDowngradeActiveNow()) {
                                Logger.i(TAG, "Active", "Bypassing $className#${m.name}")
                                if (m.returnType == Boolean::class.javaPrimitiveType || m.returnType == Boolean::class.java) {
                                    true
                                } else {
                                    null
                                }
                            } else {
                                HookProceed
                            }
                        }
                    }
                }.onFailure { e ->
                    if (e is ClassNotFoundException) {
                        Logger.d(TAG, "Probe", "Installer helper class absent: $className")
                    } else {
                        Logger.e(TAG, "SectionB", "Failed to hook Installer Helpers for $className", e)
                    }
                }
            }
        }.onFailure { e ->
            Logger.e(TAG, "SectionB", "Installer Helpers hook failed", e)
        }

        var installEntryHookCount = 0
        val installEntryTargets = listOf(
            "com.android.server.pm.InstallPackageHelper" to setOf(
                "installPackagesTraced",
                "installPackagesLI",
                "preparePackageLI",
                "preparePackage",
                "scanPackageTracedLI",
            ),
            "com.android.server.pm.ReconcilePackageUtils" to setOf("reconcilePackages"),
            "com.android.server.pm.PackageManagerServiceUtils" to setOf(
                "verifySignatures",
                "verifySignaturesCompat",
                "verifySignaturesRecover",
            ),
            "com.android.server.pm.PackageInstallerSession" to setOf(
                "streamValidateAndInstall",
                "handleStreamValidateAndInstall",
                "verifyNonStaged",
                "verifyAPKs",
                "verify",
            ),
        )
        installEntryTargets.forEach { (className, methodNames) ->
            runCatching {
                val clazz = realClassLoader.loadClass(className) ?: return@runCatching
                clazz.declaredMethods.filter {
                    it.name in methodNames && !Modifier.isAbstract(it.modifiers)
                }.forEach { m ->
                    module.hook(m).intercept { chain ->
                        if (health.isTripped) return@intercept chain.proceed()
                        var prevDepth = -1
                        val entered = try {
                            prevDepth = enterInstallVerification()
                            true
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#enter")
                            false
                        }
                        try {
                            chain.proceed()
                        } finally {
                            if (entered) {
                                try {
                                    exitInstallVerification(prevDepth)
                                    health.recordSuccess()
                                } catch (e: VirtualMachineError) {
                                    throw e
                                } catch (t: Throwable) {
                                    health.recordFailure(t, "${m.name}#exit")
                                }
                            }
                        }
                    }
                    installEntryHookCount++
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Install entry class not present: $className")
                } else {
                    Logger.e(TAG, "Error", "Failed to hook install entry $className", e)
                }
            }
        }

        var installSuspendHookCount = 0
        val installSuspendTargets = listOf(
            "com.android.server.pm.InstallPackageHelper" to setOf("executePostCommitSteps"),
            "com.android.server.permission.access.permission.PermissionService" to setOf("onPackageInstalled"),
            "com.android.server.pm.permission.PermissionManagerServiceImpl" to setOf("onPackageInstalled"),
        )
        installSuspendTargets.forEach { (className, methodNames) ->
            runCatching {
                val clazz = realClassLoader.loadClass(className) ?: return@runCatching
                clazz.declaredMethods.filter {
                    it.name in methodNames && !Modifier.isAbstract(it.modifiers)
                }.forEach { m ->
                    module.hook(m).intercept { chain ->
                        if (health.isTripped) return@intercept chain.proceed()
                        var prevDepth = -1
                        val entered = try {
                            prevDepth = enterInstallSuspension()
                            true
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#enterSuspend")
                            false
                        }
                        try {
                            chain.proceed()
                        } finally {
                            if (entered) {
                                try {
                                    exitInstallSuspension(prevDepth)
                                    health.recordSuccess()
                                } catch (e: VirtualMachineError) {
                                    throw e
                                } catch (t: Throwable) {
                                    health.recordFailure(t, "${m.name}#exitSuspend")
                                }
                            }
                        }
                    }
                    installSuspendHookCount++
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(TAG, "Probe", "Suspend boundary class not present on this build: $className")
                } else {
                    Logger.e(TAG, "Error", "Failed to hook suspend boundary $className", e)
                }
            }
        }

        if (installSuspendHookCount == 0) {
            Logger.w(TAG, "Blocked", "No install suspend boundary methods were hooked; skipping signature bypass hooks to fail closed")
            return
        }

        Logger.i(TAG, "Applied", "Hooked $installEntryHookCount install verification entry methods")

        if (installEntryHookCount == 0) {
            Logger.w(TAG, "Blocked", "No install verification entry point found; skipping signature bypass hooks to prevent global bypass")
            return
        }

        runCatching {
            val computerClassName = "com.android.server.pm.ComputerEngine"
            val clazz = realClassLoader.loadClass(computerClassName)
            clazz.declaredMethods.filter {
                it.name == "checkSignatures" && !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookInterceptGuarded(m, health) {
                    // Short-circuit before clock/Map/ThreadLocal evaluation on normal non-bypass queries.
                    if (!isSignatureBypassEnabled || !isInInstallVerification()) {
                        return@hookInterceptGuarded HookProceed
                    }
                    val isActive = shouldBypassSignature(isSignatureBypassActiveForInstall(), true)

                    if (isActive != lastSignatureActiveState) {
                        lastSignatureActiveState = isActive
                        Logger.i(TAG, "Active", "Signature Bypass state changed to: ${if (isActive) "ACTIVE" else "INACTIVE"}")
                    }

                    if (isActive) 0 else HookProceed
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "ComputerEngine absent in ClassLoader")
            } else {
                Logger.e(TAG, "SectionC", "ComputerEngine hook failed", e)
            }
        }

        runCatching {
            val utilsClass = realClassLoader.loadClass("com.android.server.pm.PackageManagerServiceUtils")
            utilsClass.declaredMethods.filter {
                it.name == "compareSignatures" &&
                    it.returnType == Int::class.javaPrimitiveType &&
                    !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookInterceptGuarded(m, health) {
                    if (!isSignatureBypassEnabled || !isInInstallVerification()) {
                        return@hookInterceptGuarded HookProceed
                    }
                    if (shouldBypassSignature(isSignatureBypassActiveForInstall(), true)) {
                        Logger.i(TAG, "Active", "Bypassed PackageManagerServiceUtils#compareSignatures")
                        0
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "PackageManagerServiceUtils absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "PackageManagerServiceUtils#compareSignatures hook failed", e)
            }
        }

        runCatching {
            val detailsClass = classLoader.loadClass("android.content.pm.SigningDetails")
            val bypassMethods = setOf(
                "checkCapability",
                "checkCapabilityRecover",
                "hasAncestorOrSelf",
                "hasAncestor",
                "signaturesMatchExactly",
                "hasCommonSignerWithCapability",
            )
            detailsClass.declaredMethods.filter {
                it.name in bypassMethods &&
                    (it.returnType == Boolean::class.javaPrimitiveType || it.returnType == Boolean::class.java) &&
                    !Modifier.isAbstract(it.modifiers)
            }.forEach { m ->
                module.hookInterceptGuarded(m, health) {
                    if (!isSignatureBypassEnabled || !isInInstallVerification()) {
                        return@hookInterceptGuarded HookProceed
                    }
                    if (shouldBypassSignature(isSignatureBypassActiveForInstall(), true)) {
                        Logger.d(TAG, "Active", "Bypassed SigningDetails#${m.name}")
                        true
                    } else {
                        HookProceed
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "SigningDetails absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "SigningDetails hook failed", e)
            }
        }
    }
}
