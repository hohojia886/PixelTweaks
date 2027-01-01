@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Native Material 3 adaptive brightness toggle mounted beside SystemUI's Compose brightness slider.
 *
 * Renders entirely with platform drawables and programmatic vector paths (`SUN_PATH` plus `A`/`M`
 * glyphs inspired by LineageOS) so it carries zero dependency on module APK resources inside the
 * SystemUI process. Tap toggles `Settings.System.SCREEN_BRIGHTNESS_MODE`; long press opens Display
 * Settings and collapses the notification shade.
 *
 * @param context Host SystemUI [Context].
 */
internal class AutoBrightnessToggleView(context: Context) : View(context) {

    private data class ThemeColors(
        val primary: Int,
        val onPrimary: Int,
        val surfaceContainerHigh: Int,
        val onSurface: Int,
    )

    private val shape = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val rippleMask = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(android.graphics.Color.WHITE)
    }
    private val iconDrawable = AutoBrightnessIconDrawable()
    private val layers = LayerDrawable(arrayOf(shape, iconDrawable))
    private val ripple: RippleDrawable

    private val cornerOnPx = dpToPx(CORNER_ON_DP).toFloat()
    private val cornerOffPx = dpToPx(CORNER_OFF_DP).toFloat()
    private val minSizePx = dpToPx(SIZE_DP)

    private var colors: ThemeColors = resolveColors()
    private var animator: ValueAnimator? = null
    private var active: Boolean? = null
    private var fraction = 0f
    private var observerRegistered = false

    private val modeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            sync(animate = true)
        }
    }

    /** Current cached auto-brightness state exposed for unit tests. */
    internal val isAutoModeForTest: Boolean
        get() = active ?: isAutoBrightnessEnabled()

    /** Active morph animator exposed for unit tests. */
    internal val activeAnimatorForTest: ValueAnimator?
        get() = animator

    init {
        val inset = ((minSizePx - dpToPx(ICON_DP)) / 2).coerceAtLeast(0)
        layers.setLayerInset(1, inset, inset, inset, inset)

        ripple = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.onSurface, RIPPLE_ALPHA)),
            layers,
            rippleMask,
        )
        background = ripple

        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = resolveSettingsLabel()
        minimumWidth = minSizePx
        minimumHeight = minSizePx

        setOnLongClickListener {
            openDisplaySettings()
            true
        }

        applyState(enabled = isAutoBrightnessEnabled(), animate = false, force = true)
    }

    /**
     * Synchronizes visual state with the current `Settings.System.SCREEN_BRIGHTNESS_MODE` value.
     *
     * @param animate True to morph corner radii and colors smoothly; false to snap immediately.
     */
    fun sync(animate: Boolean) {
        applyState(enabled = isAutoBrightnessEnabled(), animate = animate)
    }

    override fun performClick(): Boolean {
        super.performClick()
        val target = active != true
        performHapticFeedback(
            if (target) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        )
        runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                if (target) {
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                } else {
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                },
            )
            Logger.d(TAG, "Applied", "Toggled auto-brightness mode -> auto=$target")
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed writing SCREEN_BRIGHTNESS_MODE", e)
            return true
        }
        applyState(enabled = target, animate = true)
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!observerRegistered) {
            runCatching {
                context.contentResolver.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE),
                    false,
                    modeObserver,
                )
                observerRegistered = true
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed registering SCREEN_BRIGHTNESS_MODE observer", e)
            }
        }
        sync(animate = false)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        if (observerRegistered) {
            runCatching {
                context.contentResolver.unregisterContentObserver(modeObserver)
            }.onFailure { e ->
                Logger.e(TAG, "Error", "Failed unregistering SCREEN_BRIGHTNESS_MODE observer", e)
            }
            observerRegistered = false
        }
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        colors = resolveColors()
        applyState(enabled = isAutoBrightnessEnabled(), animate = false, force = true)
    }

    private fun openDisplaySettings() {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        runCatching {
            val intent = Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed launching Display Settings from auto-brightness toggle", e)
        }
        runCatching {
            val statusBarService = context.getSystemService("statusbar") ?: return@runCatching
            statusBarService.javaClass.getMethod("collapsePanels").invoke(statusBarService)
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "StatusBarService.collapsePanels unavailable: ${e.message}")
        }
    }

    private fun applyState(enabled: Boolean, animate: Boolean, force: Boolean = false) {
        if (!force && active == enabled && (animate || animator?.isRunning != true)) return

        active = enabled
        iconDrawable.setAutoMode(enabled)
        stateDescription = resolveStateDescription(enabled)
        ripple.setColor(
            ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(
                    if (enabled) colors.onPrimary else colors.onSurface,
                    RIPPLE_ALPHA,
                )
            )
        )

        val target = if (enabled) 1f else 0f
        if (!animate) {
            animator?.cancel()
            animator = null
            setFraction(target)
            return
        }

        animator?.cancel()
        val nextAnimator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = MORPH_MILLIS
            interpolator = MORPH_INTERPOLATOR
            addUpdateListener { setFraction(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) {
                        animator = null
                    }
                }
            })
        }
        animator = nextAnimator
        nextAnimator.start()
    }

    private fun setFraction(value: Float) {
        fraction = value
        val corner = cornerOffPx + (cornerOnPx - cornerOffPx) * value
        shape.cornerRadius = corner
        rippleMask.cornerRadius = corner
        shape.setColor(ColorUtils.blendARGB(colors.surfaceContainerHigh, colors.primary, value))
        iconDrawable.setTint(ColorUtils.blendARGB(colors.onSurface, colors.onPrimary, value))
        invalidate()
    }

    private fun isAutoBrightnessEnabled(): Boolean = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.onFailure { e ->
        Logger.e(TAG, "Error", "Failed reading SCREEN_BRIGHTNESS_MODE", e)
    }.getOrDefault(false)

    private fun resolveColors(): ThemeColors {
        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val fallbackPrimary = if (isDark) FALLBACK_PRIMARY_DARK else FALLBACK_PRIMARY_LIGHT
        val fallbackOnPrimary = if (isDark) FALLBACK_ON_PRIMARY_DARK else FALLBACK_ON_PRIMARY_LIGHT
        val fallbackSurface = if (isDark) FALLBACK_SURFACE_DARK else FALLBACK_SURFACE_LIGHT
        val fallbackOnSurface = if (isDark) FALLBACK_ON_SURFACE_DARK else FALLBACK_ON_SURFACE_LIGHT

        return ThemeColors(
            primary = systemUiColor("materialColorPrimary", fallbackPrimary),
            onPrimary = systemUiColor("materialColorOnPrimary", fallbackOnPrimary),
            surfaceContainerHigh = systemUiColor("materialColorSurfaceContainerHigh", fallbackSurface),
            onSurface = systemUiColor("materialColorOnSurface", fallbackOnSurface),
        )
    }

    private fun systemUiColor(name: String, fallback: Int): Int {
        val id = context.resources.getIdentifier(name, "color", IpcContract.SYSTEMUI_PACKAGE)
        if (id == 0) {
            Logger.d(TAG, "Probe", "SystemUI color $name missing; using theme fallback")
            return fallback
        }
        return runCatching { context.getColor(id) }.onFailure { e ->
            Logger.d(TAG, "Probe", "Failed reading SystemUI color $name: ${e.message}")
        }.getOrDefault(fallback)
    }

    private fun resolveSettingsLabel(): String = runCatching {
        val settingsResources = context.packageManager.getResourcesForApplication(SETTINGS_PACKAGE)
        val id = settingsResources.getIdentifier(SETTINGS_LABEL_KEY, "string", SETTINGS_PACKAGE)
        if (id != 0) settingsResources.getString(id) else DEFAULT_CONTENT_DESC
    }.onFailure { e ->
        Logger.d(TAG, "Probe", "Settings label $SETTINGS_LABEL_KEY unavailable: ${e.message}")
    }.getOrDefault(DEFAULT_CONTENT_DESC)

    private fun resolveStateDescription(enabled: Boolean): String = runCatching {
        val resName = if (enabled) "capital_on" else "capital_off"
        val id = context.resources.getIdentifier(resName, "string", "android")
        if (id != 0) context.getString(id) else if (enabled) "On" else "Off"
    }.onFailure { e ->
        Logger.d(TAG, "Probe", "State description resource lookup failed: ${e.message}")
    }.getOrDefault(if (enabled) "On" else "Off")

    private fun dpToPx(dp: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        dp,
        context.resources.displayMetrics,
    ).toInt()

    /**
     * Programmatic 24x24 vector icon drawing a sun outline paired with an `A` (auto) or `M` (manual)
     * center glyph, keeping PixelTweaks independent from host-process APK resource injection.
     */
    private class AutoBrightnessIconDrawable : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = android.graphics.Color.WHITE
        }

        private val baseSunPath = PathParser.createPathFromPathData(SUN_PATH).apply {
            fillType = Path.FillType.EVEN_ODD
        }
        private val baseAutoPath = PathParser.createPathFromPathData(AUTO_PATH).apply {
            fillType = Path.FillType.EVEN_ODD
        }
        private val baseManualPath = PathParser.createPathFromPathData(MANUAL_PATH).apply {
            fillType = Path.FillType.EVEN_ODD
        }

        private val scaledSunPath = Path()
        private val scaledAutoPath = Path()
        private val scaledManualPath = Path()
        private val transformMatrix = Matrix()

        private var isAutoMode = false

        fun setAutoMode(enabled: Boolean) {
            if (isAutoMode == enabled) return
            isAutoMode = enabled
            invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            val width = bounds.width().toFloat()
            val height = bounds.height().toFloat()
            if (width <= 0f || height <= 0f) return
            transformMatrix.reset()
            transformMatrix.setScale(width / ICON_VIEWPORT, height / ICON_VIEWPORT)
            transformMatrix.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
            baseSunPath.transform(transformMatrix, scaledSunPath)
            baseAutoPath.transform(transformMatrix, scaledAutoPath)
            baseManualPath.transform(transformMatrix, scaledManualPath)
        }

        override fun draw(canvas: Canvas) {
            canvas.drawPath(scaledSunPath, paint)
            canvas.drawPath(if (isAutoMode) scaledAutoPath else scaledManualPath, paint)
        }

        override fun setTint(tintColor: Int) {
            if (paint.color == tintColor) return
            paint.color = tintColor
            invalidateSelf()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private companion object {
        const val TAG = "QuickSettings"
        const val SETTINGS_PACKAGE = "com.android.settings"
        const val SETTINGS_LABEL_KEY = "auto_brightness_title"
        const val DEFAULT_CONTENT_DESC = "Adaptive brightness"

        const val SIZE_DP = 44f
        const val ICON_DP = 24f
        const val ICON_VIEWPORT = 24f
        const val CORNER_ON_DP = 12f
        const val CORNER_OFF_DP = 22f
        const val MORPH_MILLIS = 200L
        const val RIPPLE_ALPHA = 0x1F
        val MORPH_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)

        const val FALLBACK_PRIMARY_LIGHT = 0xFF6750A4.toInt()
        const val FALLBACK_ON_PRIMARY_LIGHT = 0xFFFFFFFF.toInt()
        const val FALLBACK_SURFACE_LIGHT = 0xFFECE6F0.toInt()
        const val FALLBACK_ON_SURFACE_LIGHT = 0xFF1D1B20.toInt()

        const val FALLBACK_PRIMARY_DARK = 0xFFD0BCFF.toInt()
        const val FALLBACK_ON_PRIMARY_DARK = 0xFF381E72.toInt()
        const val FALLBACK_SURFACE_DARK = 0xFF2B2930.toInt()
        const val FALLBACK_ON_SURFACE_DARK = 0xFFE6E0E9.toInt()

        // Standard Material/LineageOS 24x24 adaptive brightness vector path data.
        const val SUN_PATH =
            "M 20 8.69 L 20 4 L 15.31 4 L 12 0.69 L 8.69 4 L 4 4 L 4 8.69 L 0.69 12 L 4 15.31 " +
                "L 4 20 L 8.69 20 L 12 23.31 L 15.31 20 L 20 20 L 20 15.31 L 23.31 12 L 20 8.69 Z " +
                "M 18 14.48 L 18 18 L 14.48 18 L 12 20.48 L 9.52 18 L 6 18 L 6 14.48 L 3.52 12 " +
                "L 6 9.52 L 6 6 L 9.52 6 L 12 3.52 L 14.48 6 L 18 6 L 18 9.52 L 20.48 12 L 18 14.48 Z"
        const val AUTO_PATH =
            "M 11 7 L 7.8 16 L 9.7 16 L 10.4 14 L 13.6 14 L 14.3 16 L 16.2 16 L 13 7 L 11 7 Z " +
                "M 12 9 L 13.15 12.65 L 10.85 12.65 L 12 9 Z"
        const val MANUAL_PATH =
            "M 11.994 13.159 L 10.159 7.007 L 7.929 7.007 L 7.929 16 L 9.678 16 L 9.678 12.936 " +
                "L 9.56 9.809 L 11.314 16 L 12.667 16 L 14.427 9.809 L 14.31 12.936 L 14.31 16 " +
                "L 16.052 16 L 16.052 7.007 L 13.822 7.007 L 11.994 13.159 Z"
    }
}
