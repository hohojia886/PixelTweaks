package io.github.hohojia886.pixeltweaks.core.ui

import android.content.Context
import android.view.WindowManager

/**
 * Utility functions for calculating physical display dimensions and target DPI for Tablet Mode.
 */
object DensityUtils {

    /**
     * Obtains physical display bounds in pixels as a (width, height) Pair.
     *
     * @param context Host process [Context] used to resolve [WindowManager].
     * @return [Pair] containing physical screen width and height in pixels.
     */
    fun getRealScreenBounds(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return Pair(0, 0)
        val bounds = windowManager.maximumWindowMetrics.bounds
        return Pair(bounds.width(), bounds.height())
    }

    /**
     * Calculates the minimum physical screen dimension in pixels.
     *
     * @param context Host process [Context].
     * @return Smaller pixel dimension between screen width and height.
     */
    fun getRealMinPx(context: Context): Int {
        val (width, height) = getRealScreenBounds(context)
        return minOf(width, height)
    }

    internal const val MIN_TABLET_DPI = 120
    internal const val MAX_TABLET_DPI = 640

    /**
     * Calculates target DPI required to force smallest width (`sw >= 600dp`) for Tablet Mode.
     * Formula: `targetDpi = (minPx * 160) / 600`, clamped to `[MIN_TABLET_DPI, MAX_TABLET_DPI]`.
     *
     * @param minPx Minimum physical screen pixel width.
     * @return Calculated integer DPI value.
     */
    fun calculateTabletDpi(minPx: Int): Int {
        if (minPx <= 0) return 320
        return ((minPx * 160) / 600).coerceIn(MIN_TABLET_DPI, MAX_TABLET_DPI)
    }
}
