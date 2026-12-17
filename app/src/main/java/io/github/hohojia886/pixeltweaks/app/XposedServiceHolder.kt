package io.github.hohojia886.pixeltweaks.app

import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide singleton holding the active [XposedService] binder connection for the companion app.
 *
 * `XposedServiceHelper.registerListener()` clears its internal cache after the first call in a process.
 * Registering strictly once inside [PixelTweaksApp.onCreate] prevents recreated Activities or ViewModels
 * from losing [XposedService] access across navigation or configuration changes.
 */
object XposedServiceHolder {

    private const val TAG = "Ipc"

    private val initialized = AtomicBoolean(false)
    private val serviceRef = AtomicReference<XposedService?>(null)
    private val bindListeners = CopyOnWriteArrayList<(XposedService) -> Unit>()

    /** Currently bound [XposedService], or null if the framework has not bound or died. */
    val currentService: XposedService?
        get() = serviceRef.get()

    /**
     * Registers the single process-wide [XposedServiceHelper.OnServiceListener].
     * Subsequent calls within the same process are safe no-ops.
     */
    fun initialize() {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    serviceRef.set(service)
                    Logger.i(TAG, "Init", "XposedService bound (${service.frameworkName} ${service.frameworkVersion})")
                    bindListeners.forEach { listener ->
                        runCatching { listener(service) }.onFailure { e ->
                            Logger.e(TAG, "Error", "onServiceBound listener failed", e)
                        }
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    serviceRef.compareAndSet(service, null)
                    Logger.w(TAG, "Blocked", "XposedService binder died")
                }
            })
        }.onFailure { e ->
            initialized.set(false)
            Logger.e(TAG, "Error", "Failed registering XposedServiceHelper listener", e)
        }
    }

    /**
     * Subscribes a [listener] invoked whenever [XposedService] binds (and immediately if already bound).
     *
     * @param listener Callback receiving the connected [XposedService].
     */
    fun onServiceBound(listener: (XposedService) -> Unit) {
        bindListeners.add(listener)
        serviceRef.get()?.let { existing ->
            runCatching { listener(existing) }.onFailure { e ->
                Logger.e(TAG, "Error", "Immediate onServiceBound callback failed", e)
            }
        }
    }

    /** Injects a mock [XposedService] for unit tests. */
    internal fun notifyServiceBoundForTest(service: XposedService) {
        serviceRef.set(service)
        bindListeners.forEach { it(service) }
    }

    /** Clears holder state for deterministic unit testing. */
    internal fun resetForTest() {
        initialized.set(false)
        serviceRef.set(null)
        bindListeners.clear()
    }
}
