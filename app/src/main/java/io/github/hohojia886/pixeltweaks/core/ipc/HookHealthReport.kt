package io.github.hohojia886.pixeltweaks.core.ipc

import android.content.Intent
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthSnapshot

/** Runtime health snapshot bundle reported by a single hooked process. */
data class ProcessHealthReport(
    val processName: String,
    val reportedAtMillis: Long,
    val snapshots: List<FeatureHealthSnapshot>,
) {
    val trippedCount: Int get() = snapshots.count { it.circuitOpen }
    val healthyCount: Int get() = snapshots.size - trippedCount
}

/**
 * Primitive-array Intent codec for cross-process health reports.
 * Avoids Parcelable/Serializable ClassLoader mismatches across system and app processes.
 */
object HookHealthReport {

    const val MAX_SNAPSHOTS = 64
    const val MAX_ERROR_LENGTH = FeatureHealthGuard.MAX_ERROR_SUMMARY_LENGTH

    const val EXTRA_PROCESS_NAME = "health_process"
    const val EXTRA_REPORTED_AT = "health_timestamp"
    const val EXTRA_NAMES = "health_names"
    const val EXTRA_CONSECUTIVE = "health_consecutive"
    const val EXTRA_TOTAL = "health_total"
    const val EXTRA_OPEN = "health_open"
    const val EXTRA_ERRORS = "health_errors"

    fun writeToIntent(
        intent: Intent,
        processName: String,
        snapshots: List<FeatureHealthSnapshot>,
        reportedAtMillis: Long = System.currentTimeMillis(),
    ): Intent {
        val bounded = if (snapshots.size > MAX_SNAPSHOTS) snapshots.take(MAX_SNAPSHOTS) else snapshots
        val count = bounded.size
        val names = ArrayList<String>(count)
        val consecutive = IntArray(count)
        val total = LongArray(count)
        val open = BooleanArray(count)
        val errors = ArrayList<String>(count)

        bounded.forEachIndexed { index, snap ->
            names.add(snap.featureName)
            consecutive[index] = snap.consecutiveFailures.coerceAtLeast(0)
            total[index] = snap.totalFailures.coerceAtLeast(0L)
            open[index] = snap.circuitOpen
            errors.add(sanitizeError(snap.lastError) ?: "")
        }

        return intent.apply {
            putExtra(EXTRA_PROCESS_NAME, processName)
            putExtra(EXTRA_REPORTED_AT, reportedAtMillis)
            putStringArrayListExtra(EXTRA_NAMES, names)
            putExtra(EXTRA_CONSECUTIVE, consecutive)
            putExtra(EXTRA_TOTAL, total)
            putExtra(EXTRA_OPEN, open)
            putStringArrayListExtra(EXTRA_ERRORS, errors)
        }
    }

    fun readFromIntent(intent: Intent): ProcessHealthReport? {
        val processName = intent.getStringExtra(EXTRA_PROCESS_NAME)?.trim()
        if (processName.isNullOrEmpty()) return null

        val reportedAtMillis = intent.getLongExtra(EXTRA_REPORTED_AT, 0L)
        val names = intent.getStringArrayListExtra(EXTRA_NAMES)
        if (names.isNullOrEmpty()) {
            return ProcessHealthReport(processName, reportedAtMillis, emptyList())
        }

        val consecutive = intent.getIntArrayExtra(EXTRA_CONSECUTIVE)
        val total = intent.getLongArrayExtra(EXTRA_TOTAL)
        val open = intent.getBooleanArrayExtra(EXTRA_OPEN)
        val errors = intent.getStringArrayListExtra(EXTRA_ERRORS)

        val count = minOf(
            names.size,
            consecutive?.size ?: 0,
            total?.size ?: 0,
            open?.size ?: 0,
            MAX_SNAPSHOTS,
        )
        if (count <= 0) {
            return ProcessHealthReport(processName, reportedAtMillis, emptyList())
        }

        val snapshots = ArrayList<FeatureHealthSnapshot>(count)
        for (i in 0 until count) {
            val featureName = names[i]?.takeIf { it.isNotBlank() } ?: continue
            snapshots.add(
                FeatureHealthSnapshot(
                    featureName = featureName,
                    consecutiveFailures = consecutive!![i].coerceAtLeast(0),
                    totalFailures = total!![i].coerceAtLeast(0L),
                    circuitOpen = open!![i],
                    lastError = sanitizeError(errors?.getOrNull(i)),
                ),
            )
        }

        return ProcessHealthReport(processName, reportedAtMillis, snapshots)
    }

    private fun sanitizeError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val singleLine = raw.replace(Regex("[\r\n]+"), " ").trim()
        if (singleLine.isEmpty()) return null
        return if (singleLine.length <= MAX_ERROR_LENGTH) {
            singleLine
        } else {
            singleLine.take(MAX_ERROR_LENGTH - 3) + "..."
        }
    }
}
