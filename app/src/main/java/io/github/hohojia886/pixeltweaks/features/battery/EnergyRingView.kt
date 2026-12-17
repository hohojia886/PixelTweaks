package io.github.hohojia886.pixeltweaks.features.battery

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.DisplayCutout
import android.view.View
import android.view.WindowInsets
import androidx.core.graphics.toColorInt
import io.github.hohojia886.pixeltweaks.core.ui.BatteryColorManager
import kotlin.math.abs
import kotlin.math.sin

/**
 * Custom overlay [View] responsible for drawing a battery energy ring around the front camera cutout.
 *
 * Caches DisplayCutout bounds via [onApplyWindowInsets] and uses a unified 30 FPS LTPO pacer
 * for charging rainbow hue pulse, low-battery alert pulse, 3-second unlock glow aura, and 1-minute rotation.
 * Automatically pauses and hides in landscape orientation to prevent cutout drift and GPU waste.
 *
 * @param context SystemUI application [Context].
 */
internal class EnergyRingView(context: Context) : View(context) {

    companion object {
        private const val FRAME_INTERVAL_MS = 33L
        private const val LOW_BATTERY_CYCLE_MS = 60_000L
        private const val LOW_BATTERY_PULSE_WINDOW_MS = 3_000L
        private const val UNLOCK_GLOW_DURATION_MS = 3_000L
    }

    init {
        isClickable = false
        isFocusable = false
        isLongClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private var isRingEnabled = false
    private var isScreenActive = true
    private var currentLevel = 100
    private var isChargingState = false
    private var isPowerSaveState = false
    private var onlyCharging = false
    private var isRotationEnabled = false
    private var radiusOffsetDp = 0f
    private var strokeWidthDp = 2.0f

    private var isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private var animHue = 0f
    private var rotationAngle = 0f
    private var unlockGlowAlpha = 0f
    private var unlockGlowStartUptimeMs = -1L

    private var centerX = -1f
    private var centerY = -1f
    private var baseRadius = -1f

    private val pacerHandler = Handler(Looper.getMainLooper())
    private var pacerRunning = false
    private var pacerSleepingLong = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = "#33FFFFFF".toColorInt()
        strokeCap = Paint.Cap.ROUND
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = "#00E676".toColorInt()
        strokeCap = Paint.Cap.ROUND
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val arcBounds = RectF()

    private val density: Float
        get() = resources.displayMetrics.density

    private val framePacer = object : Runnable {
        override fun run() {
            if (!shouldBeVisibleNow()) {
                stopPacer()
                return
            }

            val nowUptime = SystemClock.uptimeMillis()
            val nowWall = System.currentTimeMillis()
            var needsContinuousFrames = false
            var nextDelayMs = FRAME_INTERVAL_MS

            if (isChargingState) {
                animHue = ((nowUptime % 3000L) / 3000f) * 360f
                needsContinuousFrames = true
            }

            if (isRotationEnabled) {
                rotationAngle = ((nowWall % 60000L) / 60000f) * 360f
                needsContinuousFrames = true
            }

            if (unlockGlowStartUptimeMs >= 0L) {
                val elapsed = nowUptime - unlockGlowStartUptimeMs
                if (elapsed < UNLOCK_GLOW_DURATION_MS) {
                    unlockGlowAlpha = 1.0f - (elapsed / UNLOCK_GLOW_DURATION_MS.toFloat())
                    needsContinuousFrames = true
                } else {
                    unlockGlowStartUptimeMs = -1L
                    unlockGlowAlpha = 0f
                }
            }

            val lowBatteryActive = currentLevel <= 10 && !isChargingState && !isPowerSaveState
            if (lowBatteryActive) {
                val msInMinute = nowWall % LOW_BATTERY_CYCLE_MS
                if (msInMinute < LOW_BATTERY_PULSE_WINDOW_MS) {
                    needsContinuousFrames = true
                } else if (!needsContinuousFrames) {
                    // Sleep directly until the next 1-minute low-battery pulse window.
                    nextDelayMs = (LOW_BATTERY_CYCLE_MS - msInMinute).coerceAtLeast(100L)
                }
            }

            invalidate()

            if (needsContinuousFrames || lowBatteryActive) {
                updateLtpoFrameRate(activeAnimation = needsContinuousFrames)
                pacerSleepingLong = nextDelayMs > FRAME_INTERVAL_MS
                pacerHandler.postDelayed(this, nextDelayMs)
            } else {
                stopPacer()
            }
        }
    }

    /**
     * Updates visual and operational configuration flags for the ring.
     * Evaluates visibility state and schedules the unified LTPO animation pacer.
     *
     * @param enabled Master toggle for the camera energy ring.
     * @param screenOn Whether the device display is currently on.
     * @param level Current battery percentage in the 0..100 range.
     * @param charging Whether the battery is charging or full on charger.
     * @param powerSave Whether Android power save mode is active.
     * @param onlyCharge True to display the ring only while charging.
     * @param rotation True to enable continuous 1-minute arc rotation.
     * @param offsetDp Additional radius offset in dp around the camera cutout.
     * @param strokeDp Base stroke width in dp.
     */
    fun updateConfig(
        enabled: Boolean,
        screenOn: Boolean,
        level: Int,
        charging: Boolean,
        powerSave: Boolean,
        onlyCharge: Boolean,
        rotation: Boolean,
        offsetDp: Float,
        strokeDp: Float,
    ) {
        isRingEnabled = enabled
        isScreenActive = screenOn
        currentLevel = level
        isChargingState = charging
        isPowerSaveState = powerSave
        onlyCharging = onlyCharge
        isRotationEnabled = rotation
        radiusOffsetDp = offsetDp
        strokeWidthDp = strokeDp
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        applyVisibilityAndPacer()
        invalidate()
    }

    /**
     * Triggers a 3-second unlock animation featuring stroke surge (1.3x) and a 5dp outer neon glow aura.
     */
    fun triggerUnlockGlowAnimation() {
        if (!shouldBeVisibleNow()) return
        unlockGlowStartUptimeMs = SystemClock.uptimeMillis()
        unlockGlowAlpha = 1.0f
        syncPacer()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        cacheCutoutFrom(insets.displayCutout ?: runCatching { context.display.cutout }.getOrNull())
        return super.onApplyWindowInsets(insets)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        // Force fresh cutout resolution on orientation transitions.
        centerX = -1f
        centerY = -1f
        baseRadius = -1f
        applyVisibilityAndPacer()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopPacer()
        unlockGlowStartUptimeMs = -1L
        unlockGlowAlpha = 0f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!shouldBeVisibleNow()) return

        if (centerX < 0f || centerY < 0f || baseRadius <= 0f) {
            val cutout = rootWindowInsets?.displayCutout ?: runCatching { context.display.cutout }.getOrNull()
            cacheCutoutFrom(cutout)
            if (centerX < 0f || baseRadius <= 0f) return
        }

        var strokePx = strokeWidthDp * density
        if (unlockGlowAlpha > 0f) {
            strokePx *= (1f + 0.3f * unlockGlowAlpha)
        }

        val radiusPx = baseRadius + (radiusOffsetDp * density)

        trackPaint.strokeWidth = strokeWidthDp * density
        ringPaint.strokeWidth = strokePx

        arcBounds.set(
            centerX - radiusPx,
            centerY - radiusPx,
            centerX + radiusPx,
            centerY + radiusPx,
        )

        canvas.drawArc(arcBounds, 0f, 360f, false, trackPaint)

        var ringColor = BatteryColorManager.getRingColor(isChargingState, isPowerSaveState, currentLevel, animHue)

        // Low battery pulsing alert: when level <= 10% and not charging/power save, pulse twice (3s = 1.5s x 2) every 60s.
        if (currentLevel <= 10 && !isChargingState && !isPowerSaveState) {
            val msInMinute = System.currentTimeMillis() % LOW_BATTERY_CYCLE_MS
            if (msInMinute < LOW_BATTERY_PULSE_WINDOW_MS) {
                val pulseProgress = (msInMinute % 1500L) / 1500f
                val pulseFactor = 0.4f + 0.6f * abs(sin(pulseProgress * Math.PI)).toFloat()
                val baseAlpha = Color.alpha(ringColor)
                val finalAlpha = (baseAlpha * pulseFactor).toInt().coerceIn(0, 255)
                ringColor = Color.argb(
                    finalAlpha,
                    Color.red(ringColor),
                    Color.green(ringColor),
                    Color.blue(ringColor),
                )
            }
        }

        val startAngle = -90f + if (isRotationEnabled) rotationAngle else 0f
        val sweepAngle = 360f * (currentLevel / 100f)

        if (unlockGlowAlpha > 0f) {
            glowPaint.strokeWidth = strokePx + (5f * density * unlockGlowAlpha)
            val glowAlphaInt = (160 * unlockGlowAlpha).toInt().coerceIn(0, 255)
            glowPaint.color = Color.argb(
                glowAlphaInt,
                Color.red(ringColor),
                Color.green(ringColor),
                Color.blue(ringColor),
            )
            canvas.drawArc(arcBounds, startAngle, sweepAngle, false, glowPaint)
        }

        ringPaint.color = ringColor
        canvas.drawArc(arcBounds, startAngle, sweepAngle, false, ringPaint)
    }

    internal fun shouldBeVisibleNow(): Boolean =
        isRingEnabled && isScreenActive && !isLandscape && (!onlyCharging || isChargingState)

    private fun applyVisibilityAndPacer() {
        val visibleNow = shouldBeVisibleNow()
        val targetVisibility = if (visibleNow) VISIBLE else GONE
        if (visibility != targetVisibility) {
            visibility = targetVisibility
        }
        if (visibleNow) {
            syncPacer()
        } else {
            stopPacer()
        }
    }

    private fun syncPacer() {
        if (!shouldBeVisibleNow()) {
            stopPacer()
            return
        }
        val lowBatteryAlert = currentLevel <= 10 && !isChargingState && !isPowerSaveState
        val needsPacer = isChargingState || isRotationEnabled || unlockGlowStartUptimeMs >= 0L || lowBatteryAlert
        if (needsPacer) {
            if (!pacerRunning || pacerSleepingLong) {
                pacerRunning = true
                pacerSleepingLong = false
                pacerHandler.removeCallbacks(framePacer)
                pacerHandler.post(framePacer)
            }
        } else {
            stopPacer()
        }
    }

    private fun stopPacer() {
        pacerRunning = false
        pacerSleepingLong = false
        pacerHandler.removeCallbacks(framePacer)
        updateLtpoFrameRate(activeAnimation = false)
    }

    private fun updateLtpoFrameRate(activeAnimation: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            requestedFrameRate = if (activeAnimation) {
                30f
            } else {
                REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
            }
        }
    }

    private fun cacheCutoutFrom(cutout: DisplayCutout?) {
        val rect = cutout?.boundingRects?.firstOrNull() ?: return
        centerX = rect.centerX().toFloat()
        centerY = rect.centerY().toFloat()
        baseRadius = minOf(rect.width(), rect.height()) / 2f
    }
}
