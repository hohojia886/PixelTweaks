package io.github.hohojia886.pixeltweaks.core.xposed

import io.github.hohojia886.pixeltweaks.core.logging.Logger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable diagnostic snapshot of a feature's runtime circuit breaker state.
 *
 * @property featureName Stable identifier matching [FeatureHook.name].
 * @property consecutiveFailures Count of consecutive module hook failures without a success.
 * @property totalFailures Total module failures observed since process start or test reset.
 * @property circuitOpen True once consecutive failures reached the circuit breaker threshold.
 */
data class FeatureHealthSnapshot(
    val featureName: String,
    val consecutiveFailures: Int,
    val totalFailures: Long,
    val circuitOpen: Boolean,
    val lastError: String? = null,
)

/**
 * Lock-free per-feature circuit breaker handle used on hot hook execution paths.
 *
 * Reading [isTripped] requires only a single volatile load with zero allocations.
 *
 * @property featureName Stable feature identifier for logging and diagnostics.
 * @param failureThreshold Consecutive failure count before opening the circuit.
 */
class FeatureCircuitHandle internal constructor(
    val featureName: String,
    private val failureThreshold: Int = FeatureHealthGuard.DEFAULT_FAILURE_THRESHOLD,
) {
    init {
        require(failureThreshold > 0) { "failureThreshold must be positive, got $failureThreshold" }
    }

    private val consecutiveFailures = AtomicInteger(0)
    private val totalFailures = AtomicLong(0L)
    private val tripped = AtomicBoolean(false)
    @Volatile private var lastErrorSummary: String? = null

    /**
     * Returns `true` when this feature's circuit breaker has tripped open due to repeated failures.
     */
    val isTripped: Boolean
        get() = tripped.get()

    /**
     * Resets the consecutive failure streak after a guarded module callback succeeds.
     */
    fun recordSuccess() {
        if (!tripped.get() && consecutiveFailures.get() != 0) {
            consecutiveFailures.set(0)
        }
    }

    /**
     * Records a module hook failure and opens the circuit once [failureThreshold] consecutive
     * failures have occurred, emitting a single-shot `[CircuitOpen]` log entry.
     *
     * @param throwable Exception thrown by module hook logic.
     * @param context Optional hook target or phase description for diagnostics.
     * @return `true` if the circuit is open after recording this failure.
     */
    fun recordFailure(throwable: Throwable, context: String? = null): Boolean {
        totalFailures.incrementAndGet()
        val streak = consecutiveFailures.incrementAndGet()
        lastErrorSummary = formatErrorSummary(throwable, context)
        val suffix = if (context.isNullOrBlank()) "" else " ($context)"
        if (streak >= failureThreshold) {
            if (tripped.compareAndSet(false, true)) {
                Logger.e(
                    "Hook",
                    "CircuitOpen",
                    "[$featureName] Disabled for this process after $streak consecutive failures$suffix",
                    throwable,
                )
            }
        } else {
            Logger.e(
                "Hook",
                "Error",
                "[$featureName] Hook execution failed ($streak/$failureThreshold)$suffix",
                throwable,
            )
        }
        return tripped.get()
    }

    /**
     * Immediately opens the circuit when feature hook registration fails during initialization.
     *
     * @param throwable Registration exception thrown by [FeatureHook.onHook].
     * @param context Optional package or registration phase context.
     */
    fun tripImmediately(throwable: Throwable, context: String? = null) {
        totalFailures.incrementAndGet()
        consecutiveFailures.updateAndGet { current -> maxOf(current + 1, failureThreshold) }
        lastErrorSummary = formatErrorSummary(throwable, context)
        val suffix = if (context.isNullOrBlank()) "" else " ($context)"
        if (tripped.compareAndSet(false, true)) {
            Logger.e(
                "Hook",
                "CircuitOpen",
                "[$featureName] Disabled immediately during initialization$suffix",
                throwable,
            )
        }
    }

    /**
     * Captures a diagnostic snapshot of failure counts and circuit state.
     */
    fun snapshot(): FeatureHealthSnapshot = FeatureHealthSnapshot(
        featureName = featureName,
        consecutiveFailures = consecutiveFailures.get(),
        totalFailures = totalFailures.get(),
        circuitOpen = tripped.get(),
        lastError = lastErrorSummary,
    )

    internal fun reset() {
        tripped.set(false)
        consecutiveFailures.set(0)
        totalFailures.set(0L)
        lastErrorSummary = null
    }

    private fun formatErrorSummary(throwable: Throwable, context: String?): String {
        val typeName = throwable.javaClass.simpleName.ifBlank { throwable.javaClass.name }
        val cleanMsg = throwable.message?.replace(Regex("[\r\n]+"), " ")?.trim()
        val cleanCtx = context?.replace(Regex("[\r\n]+"), " ")?.trim()
        val base = if (cleanMsg.isNullOrBlank()) typeName else "$typeName: $cleanMsg"
        val full = if (cleanCtx.isNullOrBlank()) base else "$base ($cleanCtx)"
        return if (full.length <= FeatureHealthGuard.MAX_ERROR_SUMMARY_LENGTH) {
            full
        } else {
            full.take(FeatureHealthGuard.MAX_ERROR_SUMMARY_LENGTH - 3) + "..."
        }
    }
}

/**
 * Registry of per-feature circuit breakers isolating faulty hook callbacks from target processes
 * (SystemUI, `system_server`, Pixel Launcher, and third-party apps).
 */
object FeatureHealthGuard {

    /** Default consecutive failure count before tripping a feature circuit open. */
    const val DEFAULT_FAILURE_THRESHOLD = 5

    /** Maximum length kept for single-line failure summaries inside snapshots and IPC reports. */
    const val MAX_ERROR_SUMMARY_LENGTH = 160

    private val handles = ConcurrentHashMap<String, FeatureCircuitHandle>()

    /**
     * Returns the singleton [FeatureCircuitHandle] for [featureName], creating one if absent.
     *
     * @param featureName Feature identifier matching [FeatureHook.name].
     * @param failureThreshold Consecutive failure count applied when creating a new handle.
     */
    fun handleFor(
        featureName: String,
        failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    ): FeatureCircuitHandle = handles.computeIfAbsent(featureName) {
        FeatureCircuitHandle(featureName, failureThreshold)
    }

    /** Returns whether [featureName] currently has an open circuit breaker. */
    fun isTripped(featureName: String): Boolean = handles[featureName]?.isTripped == true

    /** Returns diagnostic snapshot for [featureName], or `null` if never accessed. */
    fun snapshot(featureName: String): FeatureHealthSnapshot? = handles[featureName]?.snapshot()

    /** Returns diagnostic snapshots for all tracked features sorted by feature name. */
    fun snapshots(): List<FeatureHealthSnapshot> =
        handles.values.map { it.snapshot() }.sortedBy { it.featureName }

    /** Clears all recorded failures and open circuits. Intended strictly for unit tests. */
    fun resetForTest() {
        handles.values.forEach { it.reset() }
        handles.clear()
    }
}
