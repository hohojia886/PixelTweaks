@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi", "DEPRECATION", "SameParameterValue")

package io.github.hohojia886.pixeltweaks.features.statusbar

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.TrafficStats
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.ui.StatusBarTintManager
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfter
import java.lang.ref.WeakReference
import java.util.Collections

/**
 * Adds a real-time upload and download network speed indicator to the SystemUI status bar.
 *
 * Injects a compact 2-line [TrafficView] next to the status bar Clock, driven by a background
 * [TrafficStats] polling thread and synchronized with [StatusBarTintManager].
 */
object NetworkTrafficHook : FeatureHook {

    override val name = "NetworkTraffic"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val KB = 1000
    private const val MB = KB * KB
    private const val TAG = "Traffic"

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_NETWORK_TRAFFIC,
        PreferenceKeys.NETWORK_TRAFFIC_INTERVAL,
        PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE,
        PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD,
    )

    private val trafficViews = Collections.synchronizedList(mutableListOf<WeakReference<TrafficView>>())

    @Volatile internal var isEnabled = true
    @Volatile internal var updateInterval = 1000L
    @Volatile internal var autoHideThreshold = 1024L
    @Volatile internal var fontSizeSp = 8f
    @Volatile private var currentTint = Color.WHITE

    private val uiHandler = Handler(Looper.getMainLooper())
    private var workerHandler: Handler? = null
    @Volatile private var isPolling = false

    private val poller = object : Runnable {
        private var lastRxBytes = -1L
        private var lastTxBytes = -1L
        private var lastTime = -1L
        private var lastRxSpeed = -1L
        private var lastTxSpeed = -1L

        fun reset() {
            lastRxBytes = TrafficStats.getTotalRxBytes()
            lastTxBytes = TrafficStats.getTotalTxBytes()
            lastTime = SystemClock.elapsedRealtime()
            lastRxSpeed = -1L
            lastTxSpeed = -1L
        }

        override fun run() {
            if (!isEnabled || !isPolling) return

            var firstView: TrafficView? = null
            synchronized(trafficViews) {
                val iterator = trafficViews.iterator()
                while (iterator.hasNext()) {
                    val view = iterator.next().get()
                    if (view != null) {
                        firstView = view
                        break
                    } else {
                        iterator.remove()
                    }
                }
            }

            if (firstView == null) {
                stopPolling()
                return
            }

            val km = firstView.context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km?.isKeyguardLocked == true) {
                uiHandler.post {
                    iterateViews { view -> if (view.visibility != View.GONE) view.visibility = View.GONE }
                }
                workerHandler?.postDelayed(this, updateInterval)
                return
            }

            val now = SystemClock.elapsedRealtime()
            val newRx = TrafficStats.getTotalRxBytes()
            val newTx = TrafficStats.getTotalTxBytes()
            val deltaTimeMs = (now - lastTime).coerceAtLeast(1)

            val rxSpeed = (((newRx - lastRxBytes) * 1000L) / deltaTimeMs).coerceAtLeast(0L)
            val txSpeed = (((newTx - lastTxBytes) * 1000L) / deltaTimeMs).coerceAtLeast(0L)

            lastRxBytes = newRx
            lastTxBytes = newTx
            lastTime = now

            if ((rxSpeed != lastRxSpeed) || (txSpeed != lastTxSpeed)) {
                lastRxSpeed = rxSpeed
                lastTxSpeed = txSpeed

                uiHandler.post {
                    iterateViews { view ->
                        if ((autoHideThreshold > 0) && (rxSpeed < autoHideThreshold) && (txSpeed < autoHideThreshold)) {
                            if (view.visibility != View.GONE) view.visibility = View.GONE
                        } else if (isEnabled) {
                            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
                            view.setSpeeds(txSpeed, rxSpeed)
                        }
                    }
                }
            }
            workerHandler?.postDelayed(this, updateInterval)
        }
    }

    /**
     * Installs Clock attachment hooks and subscribes to [ModuleSettings] updates inside SystemUI.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Started", "Initializing NetworkTrafficHook (enabled=$isEnabled, interval=${updateInterval / 1000}s)")

        ctx.settings.observe(WATCHED_KEYS) { event ->
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Traffic updated: enabled=$isEnabled, interval=${updateInterval / 1000}s, font=${fontSizeSp}sp, thresh=${autoHideThreshold / 1024}KB")
            if (PreferenceKeys.NETWORK_TRAFFIC_INTERVAL in event.changedKeys) {
                workerHandler?.post { poller.reset() }
            }
            if (PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE in event.changedKeys) {
                uiHandler.post { iterateViews { it.updateFontSize(fontSizeSp) } }
            }
            updateState()
        }

        runCatching {
            val clockClass = ctx.classLoader.loadClass("com.android.systemui.statusbar.policy.Clock")
            val onAttachedMethod = findMethod(clockClass, "onAttachedToWindow")
            if (onAttachedMethod != null) {
                ctx.module.hookAfter(onAttachedMethod) { chain, _ ->
                    runCatching {
                        val clock = chain.thisObject as View
                        ProcessRuntime.notifyContextAvailable(clock.context)
                        if (isStatusBarClock(clock)) {
                            (clock.parent as? ViewGroup)?.let { parent ->
                                attachToClock(clock, parent)
                            }
                        }
                    }.onFailure { e ->
                        Logger.e(TAG, "Error", "Hitchhiker injection failed", e)
                    }
                }
            } else {
                Logger.e(TAG, "Error", "onAttachedToWindow method not found on Clock class hierarchy")
            }

            StatusBarTintManager.register(ctx.module, ctx.classLoader) { tint ->
                applyTint(tint)
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "SystemUI Clock class unavailable in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Hook setup failed", e)
            }
        }
    }

    /** Updates volatile fields directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC)
        val rawFont = settings.getFloat(PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE)
        fontSizeSp = if (rawFont > 0f) rawFont.coerceAtLeast(6f) else 8f
        val rawInterval = settings.getInt(PreferenceKeys.NETWORK_TRAFFIC_INTERVAL)
        updateInterval = (if (rawInterval > 0) rawInterval else 1) * 1000L
        val rawThreshold = settings.getInt(PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD)
        autoHideThreshold = (if (rawThreshold >= 0) rawThreshold else 1) * 1024L
    }

    /** Resets singleton state for deterministic unit testing. */
    internal fun resetForTest() {
        stopPolling()
        isEnabled = true
        updateInterval = 1000L
        autoHideThreshold = 1024L
        fontSizeSp = 8f
        currentTint = Color.WHITE
        trafficViews.clear()
    }

    private fun iterateViews(action: (TrafficView) -> Unit) {
        synchronized(trafficViews) {
            val iterator = trafficViews.iterator()
            while (iterator.hasNext()) {
                val view = iterator.next().get()
                if (view == null) {
                    iterator.remove()
                } else {
                    action(view)
                }
            }
        }
    }

    @Synchronized
    private fun startPolling() {
        if (isPolling) return
        if (workerHandler == null) {
            val thread = HandlerThread("PXTK_TrafficWorker")
            thread.start()
            workerHandler = Handler(thread.looper)
        }
        isPolling = true
        workerHandler?.post { poller.reset() }
        workerHandler?.post(poller)
    }

    @Synchronized
    private fun stopPolling() {
        isPolling = false
        workerHandler?.removeCallbacks(poller)
    }

    private fun isStatusBarClock(clock: View): Boolean {
        var current = clock.parent
        while (current != null) {
            val name = current.javaClass.name
            if (name.contains("PhoneStatusBarView") ||
                name.contains("CollapsedStatusBarFragment") ||
                name.contains("status_bar_container")
            ) {
                return true
            }
            current = current.parent
        }
        return false
    }

    private fun attachToClock(clock: View, clockParent: ViewGroup) {
        val context = clock.context
        val res = context.resources
        val pkg = "com.android.systemui"

        val targetIds = listOf(
            res.getIdentifier("status_bar_start_side_content", "id", pkg),
            res.getIdentifier("status_bar_start_side_except_heads_up", "id", pkg),
        ).filter { it != 0 }

        var current: View = clock
        var targetContainer: ViewGroup? = null

        while (current.parent is ViewGroup) {
            val parent = current.parent as ViewGroup
            val name = parent.javaClass.name
            if (targetIds.contains(parent.id)) {
                targetContainer = parent
                break
            }
            if (name.contains("PhoneStatusBarView")) {
                runCatching {
                    val fieldNames = listOf("mStartSideContent", "mStartSideContainer")
                    for (fName in fieldNames) {
                        val field = findField(parent.javaClass, fName) ?: continue
                        targetContainer = field[parent] as? ViewGroup
                        if (targetContainer != null) break
                    }
                }.onFailure { e ->
                    Logger.e(TAG, "Error", "Failed to parse PhoneStatusBarView StartSideContainer", e)
                }
                break
            }
            current = parent
        }

        val container = targetContainer ?: clockParent
        val existingView = container.findViewWithTag<View>("pixeltweaks_traffic") as? TrafficView
        if (existingView != null) {
            synchronized(trafficViews) {
                if (trafficViews.none { it.get() == existingView }) {
                    trafficViews.add(WeakReference(existingView))
                }
            }
            return
        }

        val trafficView = TrafficView(context).apply {
            tag = "pixeltweaks_traffic"
            visibility = if (isEnabled) View.VISIBLE else View.GONE
            updateStyle(fontSizeSp, currentTint)
        }

        val params = try {
            val layoutClass = when (container) {
                is LinearLayout -> LinearLayout.LayoutParams::class.java
                is FrameLayout -> FrameLayout.LayoutParams::class.java
                else -> ViewGroup.MarginLayoutParams::class.java
            }
            val lp = layoutClass.getConstructor(Int::class.java, Int::class.java)
                .newInstance(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

            (lp as ViewGroup.MarginLayoutParams).apply {
                leftMargin = dp(context, 4)
                rightMargin = dp(context, 4)
            }
            (lp as? LinearLayout.LayoutParams)?.apply { gravity = Gravity.CENTER_VERTICAL; weight = 0f }
            (lp as? FrameLayout.LayoutParams)?.apply { gravity = Gravity.CENTER_VERTICAL }
            lp as ViewGroup.LayoutParams
        } catch (e: Throwable) {
            Logger.d(TAG, "Error", "Failed to construct container LayoutParams, falling back to LinearLayout.LayoutParams: ${e.message}")
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_VERTICAL
                leftMargin = dp(context, 4)
                rightMargin = dp(context, 4)
            }
        }

        container.addView(trafficView, -1, params)
        synchronized(trafficViews) { trafficViews.add(WeakReference(trafficView)) }
        (clock as? TextView)?.let { applyTint(it.currentTextColor) }
        startPolling()
        Logger.i(TAG, "Success", "Precision-injected to ${container.javaClass.simpleName}")
    }

    private fun applyTint(tint: Int) {
        currentTint = tint
        uiHandler.post { iterateViews { it.updateColor(currentTint) } }
    }

    private fun updateState() {
        if (isEnabled) startPolling() else stopPolling()
        uiHandler.post {
            val visibility = if (isEnabled) View.VISIBLE else View.GONE
            iterateViews { it.visibility = visibility }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    @SuppressLint("ViewConstructor")
    private class TrafficView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        private var txText = "0 B"
        private var rxText = "0 B"
        private var fontSizePx = 0f

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            updateColor(StatusBarTintManager.currentTint)
            startPolling()
        }

        fun updateStyle(sizeSp: Float, color: Int) {
            fontSizePx = sizeSp * resources.displayMetrics.scaledDensity
            paint.textSize = fontSizePx
            paint.color = color
            requestLayout()
            invalidate()
        }

        fun updateColor(color: Int) {
            paint.color = color
            invalidate()
        }

        fun updateFontSize(sizeSp: Float) {
            fontSizePx = sizeSp * resources.displayMetrics.scaledDensity
            paint.textSize = fontSizePx
            requestLayout()
            invalidate()
        }

        fun setSpeeds(tx: Long, rx: Long) {
            txText = formatSpeed(tx)
            rxText = formatSpeed(rx)
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val txWidth = paint.measureText(txText)
            val rxWidth = paint.measureText(rxText)
            val maxWidth = maxOf(txWidth, rxWidth).toInt()
            val fm = paint.fontMetrics
            val fontHeight = fm.descent - fm.ascent
            setMeasuredDimension(maxWidth + 8, (fontHeight * 2.2).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            val centerX = width / 2f
            val fm = paint.fontMetrics
            val singleLineHeight = fm.descent - fm.ascent
            val totalHeight = singleLineHeight * 2
            val startY = ((height - totalHeight) / 2f) - fm.ascent

            canvas.drawText(txText, centerX, startY, paint)
            canvas.drawText(rxText, centerX, startY + singleLineHeight, paint)
        }

        private fun formatSpeed(bytesPerSec: Long): String {
            return when {
                bytesPerSec >= MB -> formatValue(bytesPerSec, MB, "M")
                bytesPerSec >= KB -> formatValue(bytesPerSec, KB, "K")
                else -> "$bytesPerSec B"
            }
        }

        private fun formatValue(bytes: Long, unit: Int, suffix: String): String {
            val integral = bytes / unit
            return if (integral >= 10) {
                "$integral$suffix"
            } else {
                val decimal = ((bytes * 10) / unit) % 10
                "$integral.$decimal$suffix"
            }
        }
    }
}
