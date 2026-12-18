@file:Suppress("DiscouragedPrivateApi", "PrivateApi")

package io.github.hohojia886.pixeltweaks.core.xposed

import android.app.Application
import android.content.Context
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    @Volatile var currentContext: Context? = null
        private set

    @Volatile var moduleUid: Int = -1
        private set

    internal var deRetryDelaysMs: List<Long> = listOf(1500L, 5000L, 12000L)

    private val contextBound = AtomicBoolean(false)
    private val appAnchorsInstalled = AtomicBoolean(false)
    private val sysServerHookInstalled = AtomicBoolean(false)
    private val retryScheduled = AtomicBoolean(false)
    private val unlockRetryListenerRegistered = AtomicBoolean(false)
    private val contextReadyCallbacks = CopyOnWriteArrayList<(Context) -> Unit>()
    private val retryFutures = CopyOnWriteArrayList<Future<*>>()
    private val bindLock = Any()

    private val retryExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "PXTK_DeRetry").apply { isDaemon = true }
    }

    private val unlockRetryListener: () -> Unit = {
        val ctx = currentContext
        if (ctx != null && contextBound.get() && !ModuleSettings.isDeReconciled) {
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
                        } else if (!ModuleSettings.isDeReconciled) {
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
                        } else if (!ModuleSettings.isDeReconciled) {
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
        val ctx = currentContext
        if (ctx != null && contextBound.get()) {
            runCatching { callback(ctx) }.onFailure { e ->
                Logger.e(TAG, "Error", "Immediate onContextReady callback failed", e)
            }
            return
        }

        contextReadyCallbacks.add(callback)
        // Re-check in case bindContext completed concurrently between checks
        val raceCtx = currentContext
        if (raceCtx != null && contextBound.get() && contextReadyCallbacks.remove(callback)) {
            runCatching { callback(raceCtx) }.onFailure { e ->
                Logger.e(TAG, "Error", "Raced onContextReady callback failed", e)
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

            val receiverRegistered = IpcContract.registerSecureReceiver(appCtx, moduleUid) { intent ->
                ModuleSettings.applyBroadcast(intent)
            }
            if (!receiverRegistered) {
                // Retry on subsequent lifecycle anchor (e.g., if Context wasn't fully attached yet)
                Logger.d(TAG, "Init", "Deferred context binding; receiver registration failed for ${appCtx.packageName}")
                return
            }

            currentContext = appCtx
            contextBound.set(true)
            Logger.i(TAG, "Init", "ProcessRuntime bound cleanly for ${appCtx.packageName} (moduleUid=$moduleUid)")
        }

        // Reconcile DE preferences before running callbacks so feature setup sees authoritative settings.
        val reconciled = ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)
        if (!reconciled) {
            scheduleDeReconciliationRetries(appCtx)
            if (appCtx.packageName == "com.android.systemui" &&
                unlockRetryListenerRegistered.compareAndSet(false, true)
            ) {
                SystemUiEventHub.addUserPresentListener(unlockRetryListener)
            }
        }

        val pending = contextReadyCallbacks.toList()
        contextReadyCallbacks.clear()
        pending.forEach { callback ->
            runCatching {
                callback(appCtx)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "onContextReady callback failed", e)
            }
        }
    }

    private fun scheduleDeReconciliationRetries(context: Context) {
        if (!retryScheduled.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        deRetryDelaysMs.forEach { delayMs ->
            val future = retryExecutor.schedule(
                {
                    if (!contextBound.get() || ModuleSettings.isDeReconciled) return@schedule
                    runCatching {
                        if (ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)) {
                            if (unlockRetryListenerRegistered.compareAndSet(true, false)) {
                                SystemUiEventHub.removeUserPresentListener(unlockRetryListener)
                            }
                            Logger.i(TAG, "Sync", "Deferred DE reconciliation succeeded after ${delayMs}ms for ${appCtx.packageName}")
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "Sync", "Deferred DE reconciliation attempt (${delayMs}ms) failed", e)
                    }
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
            retryFutures.add(future)
        }
    }

    private fun triggerAsyncDeReconciliation(context: Context) {
        val appCtx = context.applicationContext ?: context
        val future = retryExecutor.submit {
            if (!contextBound.get() || ModuleSettings.isDeReconciled) return@submit
            runCatching {
                if (ModuleSettings.reconcileWithDeviceProtectedStorage(appCtx)) {
                    if (unlockRetryListenerRegistered.compareAndSet(true, false)) {
                        SystemUiEventHub.removeUserPresentListener(unlockRetryListener)
                    }
                    Logger.i(TAG, "Sync", "Lifecycle/unlock DE reconciliation succeeded for ${appCtx.packageName}")
                }
            }.onFailure { e ->
                Logger.e(TAG, "Sync", "Lifecycle/unlock DE reconciliation failed", e)
            }
        }
        retryFutures.add(future)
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
            contextBound.set(false)
            appAnchorsInstalled.set(false)
            sysServerHookInstalled.set(false)
            retryScheduled.set(false)
            unlockRetryListenerRegistered.set(false)
            deRetryDelaysMs = listOf(1500L, 5000L, 12000L)
            retryFutures.forEach { runCatching { it.cancel(false) } }
            retryFutures.clear()
            SystemUiEventHub.removeUserPresentListener(unlockRetryListener)
            contextReadyCallbacks.clear()
            sysContextFallbackRef = null
        }
    }
}
