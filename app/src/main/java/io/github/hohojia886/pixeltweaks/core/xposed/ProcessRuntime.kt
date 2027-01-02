@file:Suppress("DiscouragedPrivateApi", "PrivateApi")

package io.github.hohojia886.pixeltweaks.core.xposed

import android.app.Application
import android.content.Context
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages process-level Application [Context] acquisition, single BroadcastReceiver registration,
 * and DE preference reconciliation across hooked Android processes.
 *
 * Unlike hooking solely `android.app.Application#onCreate()` (an empty `return-void` boot-image method
 * frequently inlined by ART on AOT `.odex` builds without `--inline-max-code-units=0`), this runtime
 * installs multiple idempotent lifecycle anchors, deoptimizes callers, and accepts opportunistic View contexts
 * so settings updates and `onContextReady` setup callbacks never silently fail to attach.
 */
object ProcessRuntime {

    private const val TAG = "Runtime"
    private const val MAX_ASYNC_RECONCILE_ATTEMPTS = 8

    @Volatile var currentContext: Context? = null
        private set

    @Volatile var moduleUid: Int = -1
        private set

    @Volatile private var contextReady: Boolean = false

    internal var deRetryDelaysMs: List<Long> = listOf(1500L, 5000L, 12000L)

    private val contextBound = AtomicBoolean(false)
    private val appAnchorsInstalled = AtomicBoolean(false)
    private val sysServerHookInstalled = AtomicBoolean(false)
    private val retryScheduled = AtomicBoolean(false)
    private val asyncReconcileInFlight = AtomicBoolean(false)
    private val asyncReconcileAttempts = AtomicInteger(0)
    private val unlockRetryListenerRegistered = AtomicBoolean(false)
    private val bindLock = Any()
    private val retryLock = Any()
    private val contextReadyCallbacks = mutableListOf<(Context) -> Unit>()
    private val retryFutures = mutableListOf<Future<*>>()

    private val retryExecutorLazy = lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "PXTK_DeRetry").apply { isDaemon = true }
        }
    }
    private val retryExecutor get() = retryExecutorLazy.value

    internal val pendingRetryFutureCountForTest: Int
        get() = synchronized(retryLock) { retryFutures.count { !it.isDone && !it.isCancelled } }

    internal val isDeRetryScheduledForTest: Boolean
        get() = retryScheduled.get()

    internal fun isDeReconciliationEligible(packageName: String?): Boolean =
        packageName != null && (
            packageName in IpcContract.TARGET_BROADCAST_PACKAGES ||
                packageName == IpcContract.PACKAGE_NAME
        )

    private val unlockRetryListener: () -> Unit = {
        val ctx = currentContext
        if (ctx != null && contextReady && !ModuleSettings.isDeReconciled && isDeReconciliationEligible(ctx.packageName)) {
            triggerAsyncDeReconciliation(ctx)
        }
    }

    private var sysContextFallbackRef: WeakReference<Context>? = null

    /**
     * Initializes [ProcessRuntime] for an application process (`com.android.systemui`, Launcher, etc.).
     * Binds immediately if `ActivityThread.currentApplication()` is already populated; otherwise
     * attaches multi-anchor lifecycle hooks before `Application` creation completes.
     *
     * @param module Active [XposedModule] instance.
     * @param classLoader Target process [ClassLoader] (resolved via `onPackageReady`).
     * @param appClassName Optional declared `Application` subclass name from `ApplicationInfo.className`.
     */
    fun initForApp(module: XposedModule, classLoader: ClassLoader, appClassName: String? = null) {
        updateModuleUid(module)

        val existingApp = readCurrentApplication(classLoader)
        if (existingApp != null) {
            Logger.i(TAG, "Init", "Existing Application context found (${existingApp.packageName}); binding runtime")
            bindContext(existingApp)
            return
        }

        if (!appAnchorsInstalled.compareAndSet(false, true)) {
            return
        }

        // Anchor 1: Instrumentation#callApplicationOnCreate(Application) + deoptimize ActivityThread#handleBindApplication
        runCatching {
            val instClass = classLoader.loadClass("android.app.Instrumentation")
            instClass.declaredMethods.filter { it.name == "callApplicationOnCreate" }.forEach { method ->
                module.hookAfter(method) { chain, _ ->
                    val app = chain.args.firstOrNull { it is Context } as? Context
                        ?: (chain.args.firstOrNull() as? Context)
                    if (app != null) {
                        if (!contextBound.get()) {
                            bindContext(app)
                        } else if (contextReady && !ModuleSettings.isDeReconciled && isDeReconciliationEligible(app.packageName)) {
                            triggerAsyncDeReconciliation(app)
                        }
                    }
                }
            }
            val atClass = classLoader.loadClass("android.app.ActivityThread")
            atClass.declaredMethods.filter { it.name == "handleBindApplication" }.forEach { method ->
                module.safeDeoptimize(method, TAG)
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Instrumentation/ActivityThread unavailable in current ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed installing Instrumentation callApplicationOnCreate anchor", e)
            }
        }

        // Anchor 2: Application#attach(Context) (callers deoptimized natively by Vector/LSPosed)
        runCatching {
            val appClass = classLoader.loadClass("android.app.Application")
            appClass.declaredMethods.filter { it.name == "attach" && it.parameterCount == 1 }.forEach { method ->
                module.hookAfter(method) { chain, _ ->
                    val app = chain.thisObject as? Context
                        ?: (chain.args.getOrNull(0) as? Context)
                    if (app != null) {
                        bindContext(app)
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "android.app.Application unavailable in current ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed installing Application.attach anchor", e)
            }
        }

        // Anchor 3: Application#onCreate() + deoptimize concrete Application subclass onCreate()
        runCatching {
            val appClass = classLoader.loadClass("android.app.Application")
            appClass.declaredMethods.find { it.name == "onCreate" && it.parameterCount == 0 }?.let { onCreate ->
                module.hookAfter(onCreate) { chain, _ ->
                    val app = chain.thisObject as? Context
                    if (app != null) {
                        if (!contextBound.get()) {
                            bindContext(app)
                        } else if (contextReady && !ModuleSettings.isDeReconciled && isDeReconciliationEligible(app.packageName)) {
                            triggerAsyncDeReconciliation(app)
                        }
                    }
                }
            }
            if (!appClassName.isNullOrBlank() && appClassName != Application::class.java.name) {
                runCatching {
                    val concreteAppClass = classLoader.loadClass(appClassName)
                    concreteAppClass.declaredMethods.filter { it.name == "onCreate" && it.parameterCount == 0 }.forEach { m ->
                        module.safeDeoptimize(m, TAG)
                    }
                }.onFailure { e ->
                    if (e is ClassNotFoundException) {
                        Logger.d(TAG, "Probe", "Concrete Application class not loadable: $appClassName")
                    } else {
                        Logger.e(TAG, "Error", "Failed deoptimizing concrete Application#onCreate on $appClassName", e)
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Application.onCreate anchor skipped: ClassNotFound")
            } else {
                Logger.e(TAG, "Error", "Failed installing Application.onCreate anchor", e)
            }
        }
    }

    /**
     * Initializes [ProcessRuntime] inside `system_server` by deferring Context binding and IPC
     * receiver registration until `ActivityManagerService#systemReady` has completed.
     *
     * @param module Active [XposedModule] instance.
     * @param classLoader System server [ClassLoader].
     */
    fun initForSystemServer(module: XposedModule, classLoader: ClassLoader) {
        updateModuleUid(module)
        if (!sysServerHookInstalled.compareAndSet(false, true)) {
            return
        }

        runCatching {
            val amsClass = classLoader.loadClass("com.android.server.am.ActivityManagerService")
            val systemReadyMethods = amsClass.declaredMethods.filter { it.name == "systemReady" }
            if (systemReadyMethods.isEmpty()) {
                Logger.e(TAG, "Error", "No ActivityManagerService.systemReady method found")
                return
            }

            systemReadyMethods.forEach { systemReady ->
                module.hookAfter(systemReady) { _, _ ->
                    if (contextBound.get()) return@hookAfter
                    Logger.i(TAG, "Started", "AMS systemReady reached; initializing system_server runtime")
                    val sysCtx = getSystemContextFallback(classLoader)
                    if (sysCtx != null) {
                        bindContext(sysCtx)
                    } else {
                        Logger.e(TAG, "Error", "AMS systemReady completed but system Context was null")
                    }
                }
            }
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed hooking ActivityManagerService#systemReady", e)
        }
    }

    /**
     * Registers a callback invoked once a valid process [Context] is bound and DE preferences have
     * been reconciled. Executes immediately if the context is already available.
     *
     * @param callback Lifecycle callback receiving the process Application (or system_server) [Context].
     */
    fun onContextReady(callback: (Context) -> Unit) {
        val readyCtx = synchronized(bindLock) {
            if (contextReady) {
                currentContext
            } else {
                contextReadyCallbacks.add(callback)
                null
            }
        }
        if (readyCtx != null) {
            runCatching { callback(readyCtx) }.onFailure { e ->
                Logger.e(TAG, "Error", "Immediate onContextReady callback failed", e)
            }
        }
    }

    /**
     * Self-healing hook callable from any UI hook (`View.context`, `Clock`, `OverviewActionsView`)
     * to lazily bind the process [Context] if earlier `Application` lifecycle anchors were skipped.
     *
     * @param context Any host UI [Context] obtained from an attached View or controller.
     */
    fun notifyContextAvailable(context: Context?) {
        if (context == null || contextBound.get()) return
        val appCtx = context.applicationContext ?: context
        bindContext(appCtx)
    }

    /**
     * Returns the process's `ActivityThread.getSystemContext()` strictly for internal `system_server`
     * or service lookups (never for non-1000 cross-process ContentProvider queries).
     *
     * @param classLoader Host process [ClassLoader].
     * @return Cached system [Context], or null if unavailable.
     */
    fun getSystemContextFallback(classLoader: ClassLoader): Context? {
        sysContextFallbackRef?.get()?.let { return it }
        return runCatching {
            val atClass = classLoader.loadClass("android.app.ActivityThread")
            val at = atClass.getDeclaredMethod("currentActivityThread").invoke(null) ?: return null
            val context = atClass.getDeclaredMethod("getSystemContext").invoke(at) as? Context
            context?.let { sysContextFallbackRef = WeakReference(it) }
            context
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed retrieving ActivityThread#getSystemContext", e)
        }.getOrNull()
    }

    private fun bindContext(context: Context) {
        val appCtx = context.applicationContext ?: context
        synchronized(bindLock) {
            if (contextBound.get()) return

            val healthHandler: ((Int) -> Unit)? = if (isDeReconciliationEligible(appCtx.packageName)) {
                { senderUid ->
                    BroadcastSender.sendHealthReport(
                        context = appCtx,
                        processName = appCtx.packageName,
                        snapshots = FeatureHealthGuard.snapshots(),
                        targetUid = senderUid,
                    )
                }
            } else {
                null
            }
            val receiverRegistered = IpcContract.registerSecureReceiver(
                context = appCtx,
                moduleUid = moduleUid,
                onVerifiedBroadcast = { intent -> ModuleSettings.applyBroadcast(intent) },
                onHealthReportRequested = healthHandler,
            )
            if (!receiverRegistered) {
                // Retry on subsequent lifecycle anchor (e.g., if Context wasn't fully attached yet)
                Logger.d(TAG, "Init", "Deferred context binding; receiver registration failed for ${appCtx.packageName}")
                return
            }

            currentContext = appCtx
            contextBound.set(true)
            Logger.i(TAG, "Init", "ProcessRuntime bound cleanly for ${appCtx.packageName} (moduleUid=$moduleUid)")
        }

        if (isDeReconciliationEligible(appCtx.packageName)) {
            // Reconcile DE preferences before running callbacks so feature setup sees authoritative settings.
            val reconciled = ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)
            if (!reconciled) {
                scheduleDeReconciliationRetries(appCtx)
                if (appCtx.packageName == IpcContract.SYSTEMUI_PACKAGE &&
                    unlockRetryListenerRegistered.compareAndSet(false, true)
                ) {
                    SystemUiEventHub.ensureRegistered(appCtx)
                    SystemUiEventHub.addUserPresentListener(unlockRetryListener)
                }
            }
        }

        val pending = synchronized(bindLock) {
            if (!contextBound.get() || currentContext !== appCtx) return
            contextReady = true
            val snapshot = contextReadyCallbacks.toList()
            contextReadyCallbacks.clear()
            snapshot
        }
        pending.forEach { callback ->
            runCatching {
                callback(appCtx)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "onContextReady callback failed", e)
            }
        }
    }

    private fun scheduleDeReconciliationRetries(context: Context) {
        val appCtx = context.applicationContext ?: context
        if (!isDeReconciliationEligible(appCtx.packageName)) return
        if (!retryScheduled.compareAndSet(false, true)) return
        deRetryDelaysMs.forEach { delayMs ->
            val future = retryExecutor.schedule(
                {
                    if (!contextBound.get() || ModuleSettings.isDeReconciled) return@schedule
                    runCatching {
                        if (ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)) {
                            onDeReconciliationSucceeded()
                            Logger.i(TAG, "Sync", "Deferred DE reconciliation succeeded after ${delayMs}ms for ${appCtx.packageName}")
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "Sync", "Deferred DE reconciliation attempt (${delayMs}ms) failed", e)
                    }
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
            trackRetryFuture(future)
        }
    }

    private fun triggerAsyncDeReconciliation(context: Context) {
        val appCtx = context.applicationContext ?: context
        if (!isDeReconciliationEligible(appCtx.packageName) || !contextBound.get() || ModuleSettings.isDeReconciled) return
        if (!asyncReconcileInFlight.compareAndSet(false, true)) return
        if (asyncReconcileAttempts.incrementAndGet() > MAX_ASYNC_RECONCILE_ATTEMPTS) {
            asyncReconcileInFlight.set(false)
            return
        }
        try {
            val future = retryExecutor.submit {
                try {
                    if (!contextBound.get() || ModuleSettings.isDeReconciled) return@submit
                    runCatching {
                        if (ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)) {
                            onDeReconciliationSucceeded()
                            Logger.i(TAG, "Sync", "Lifecycle/unlock DE reconciliation succeeded for ${appCtx.packageName}")
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "Sync", "Lifecycle/unlock DE reconciliation failed", e)
                    }
                } finally {
                    asyncReconcileInFlight.set(false)
                }
            }
            trackRetryFuture(future)
        } catch (t: Throwable) {
            asyncReconcileInFlight.set(false)
            throw t
        }
    }

    private fun onDeReconciliationSucceeded() {
        if (unlockRetryListenerRegistered.compareAndSet(true, false)) {
            SystemUiEventHub.removeUserPresentListener(unlockRetryListener)
        }
        synchronized(retryLock) {
            retryFutures.forEach { future ->
                if (!future.isDone) {
                    runCatching { future.cancel(false) }
                }
            }
            retryFutures.clear()
        }
    }

    private fun trackRetryFuture(future: Future<*>) {
        synchronized(retryLock) {
            retryFutures.removeAll { it.isDone || it.isCancelled }
            retryFutures.add(future)
        }
    }

    private fun updateModuleUid(module: XposedModule) {
        runCatching {
            val uid = module.moduleApplicationInfo.uid
            if (uid > 0) moduleUid = uid
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Unable to read moduleApplicationInfo.uid: ${e.message}")
        }
    }

    private fun readCurrentApplication(classLoader: ClassLoader): Context? {
        return runCatching {
            val atClass = classLoader.loadClass("android.app.ActivityThread")
            val at = atClass.getDeclaredMethod("currentActivityThread").invoke(null) ?: return null
            atClass.getDeclaredMethod("currentApplication").invoke(at) as? Context
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "ActivityThread#currentApplication unavailable: ${e.message}")
        }.getOrNull()
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        synchronized(bindLock) {
            currentContext = null
            moduleUid = -1
            contextReady = false
            contextBound.set(false)
            appAnchorsInstalled.set(false)
            sysServerHookInstalled.set(false)
            retryScheduled.set(false)
            asyncReconcileInFlight.set(false)
            asyncReconcileAttempts.set(0)
            unlockRetryListenerRegistered.set(false)
            deRetryDelaysMs = listOf(1500L, 5000L, 12000L)
            synchronized(retryLock) {
                retryFutures.forEach { runCatching { it.cancel(false) } }
                retryFutures.clear()
            }
            SystemUiEventHub.removeUserPresentListener(unlockRetryListener)
            contextReadyCallbacks.clear()
            sysContextFallbackRef = null
        }
    }
}
