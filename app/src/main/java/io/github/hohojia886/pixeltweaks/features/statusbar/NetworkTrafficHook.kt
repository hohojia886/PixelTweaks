@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi", "DEPRECATION", "SameParameterValue")

package io.github.hohojia886.pixeltweaks.features.statusbar

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.TrafficStats
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub
import io.github.hohojia886.pixeltweaks.core.ui.StatusBarTintManager
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adds a real-time upload and download network speed indicator to the SystemUI status bar.
 *
 * Injects a compact 2-line [TrafficView] next to the status bar Clock, driven by an event-gated
 * background [TrafficStats] polling thread and synchronized with [StatusBarTintManager] and
 * [SystemUiEventHub].
 */
object NetworkTrafficHook : FeatureHook {

    override val name = "NetworkTraffic"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val KB = 1000L
    private const val MB = KB * KB
    private const val GB = MB * KB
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
    @Volatile internal var isScreenOn = true
    @Volatile internal var hasActiveNetwork = true
    @Volatile internal var isPausedForKeyguard = false
    @Volatile private var currentTint = Color.WHITE

    private val uiHandler = Handler(Looper.getMainLooper())
    private var workerHandler: Handler? = null
    @Volatile private var isPolling = false
    @Volatile private var forceNextUiUpdate = false
    @Volatile private var lastMeasuredRxSpeed = 0L
    @Volatile private var lastMeasuredTxSpeed = 0L

    private val isHooked = AtomicBoolean(false)
    private val monitorsRegistered = AtomicBoolean(false)
    private var networkCallbackRef: ConnectivityManager.NetworkCallback? = null
    private var connectivityManagerRef: ConnectivityManager? = null
    private var cachedStartSideContentId = 0
    private var cachedStartSideExceptHeadsUpId = 0
    private var resourceIdsCached = false

    private val screenListener: (Boolean) -> Unit = { screenOn ->
        isScreenOn = screenOn
        if (screenOn) {
            val viewContext = firstLiveViewContext()
            isPausedForKeyguard = viewContext?.let { isKeyguardLocked(it) } ?: false
        }
        evaluatePollingState()
    }

    private val userPresentListener: () -> Unit = {
        isPausedForKeyguard = false
        evaluatePollingState()
    }

    private val resetAndScheduleTask = Runnable {
        poller.reset()
        scheduleNextPoll()
    }

    private val poller = object : Runnable {
        private var lastRxBytes = -1L
        private var lastTxBytes = -1L
        private var lastTime = -1L
        private var lastRxSpeed = -1L
        private var lastTxSpeed = -1L

        fun reset() {
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            val unsupported = TrafficStats.UNSUPPORTED.toLong()
            lastRxBytes = if (rx == unsupported || rx < 0L) -1L else rx
            lastTxBytes = if (tx == unsupported || tx < 0L) -1L else tx
            lastTime = SystemClock.elapsedRealtime()
            lastRxSpeed = -1L
            lastTxSpeed = -1L
            lastMeasuredRxSpeed = 0L
            lastMeasuredTxSpeed = 0L
            forceNextUiUpdate = true
        }

        override fun run() {
            if (!shouldPoll() || !isPolling) return

            val firstView = firstLiveView()
            if (firstView == null) {
                stopPolling()
                return
            }

            if (isKeyguardLocked(firstView.context)) {
                isPausedForKeyguard = true
                stopPolling()
                uiHandler.post {
                    iterateViews { view -> if (view.visibility != View.GONE) view.visibility = View.GONE }
                }
                return
            }

            val now = SystemClock.elapsedRealtime()
            val unsupported = TrafficStats.UNSUPPORTED.toLong()
            val newRx = TrafficStats.getTotalRxBytes()
            val newTx = TrafficStats.getTotalTxBytes()

            if (newRx == unsupported || newTx == unsupported || newRx < 0L || newTx < 0L) {
                lastRxBytes = -1L
                lastTxBytes = -1L
                lastTime = now
                scheduleNextPoll()
                return
            }

            if (lastRxBytes < 0L || lastTxBytes < 0L || newRx < lastRxBytes || newTx < lastTxBytes) {
                lastRxBytes = newRx
                lastTxBytes = newTx
                lastTime = now
                scheduleNextPoll()
                return
            }

            val deltaTimeMs = now - lastTime
            val rxSpeed = computeBytesPerSecond(newRx - lastRxBytes, deltaTimeMs)
            val txSpeed = computeBytesPerSecond(newTx - lastTxBytes, deltaTimeMs)
            if (rxSpeed == null || txSpeed == null) {
                scheduleNextPoll()
                return
            }

            lastRxBytes = newRx
            lastTxBytes = newTx
            lastTime = now
            lastMeasuredRxSpeed = rxSpeed
            lastMeasuredTxSpeed = txSpeed

            if (forceNextUiUpdate || rxSpeed != lastRxSpeed || txSpeed != lastTxSpeed) {
                forceNextUiUpdate = false
                lastRxSpeed = rxSpeed
                lastTxSpeed = txSpeed
                uiHandler.post { applyVisibilityForSpeeds(rxSpeed, txSpeed) }
            }
            scheduleNextPoll()
        }
    }

    /**
     * Installs Clock attachment hooks and subscribes to [ModuleSettings] updates inside SystemUI.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "NetworkTrafficHook already installed in ${ctx.packageName}")
            return
        }
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Started", "Initializing NetworkTrafficHook (enabled=$isEnabled, interval=${updateInterval / 1000}s)")

        ctx.settings.observe(WATCHED_KEYS) { event ->
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Traffic updated: enabled=$isEnabled, interval=${updateInterval / 1000}s, font=${fontSizeSp}sp, thresh=${autoHideThreshold / 1024}KB")
            if (PreferenceKeys.NETWORK_TRAFFIC_INTERVAL in event.changedKeys) {
                reschedulePollingIfActive()
            }
            if (PreferenceKeys.NETWORK_TRAFFIC_THRESHOLD in event.changedKeys) {
                forceNextUiUpdate = true
                uiHandler.post { applyVisibilityForSpeeds(lastMeasuredRxSpeed, lastMeasuredTxSpeed) }
            }
            if (PreferenceKeys.NETWORK_TRAFFIC_FONT_SIZE in event.changedKeys) {
                uiHandler.post { iterateViews { it.updateFontSize(fontSizeSp) } }
            }
            evaluatePollingState()
        }

        ctx.runtime.onContextReady { app ->
            ensureEnvironmentMonitors(app)
        }

        runCatching {
            val health = FeatureHealthGuard.handleFor(name)
            val clockClass = ctx.classLoader.loadClass("com.android.systemui.statusbar.policy.Clock")
            val onAttachedMethod = resolveClockAttachedMethod(clockClass)
            if (onAttachedMethod != null) {
                ctx.module.hookAfterGuarded(onAttachedMethod, health) { chain, _ ->
                    val clock = chain.thisObject as? View ?: return@hookAfterGuarded
                    if (!clockClass.isInstance(clock)) return@hookAfterGuarded
                    ProcessRuntime.notifyContextAvailable(clock.context)
                    ensureEnvironmentMonitors(clock.context)
                    if (isStatusBarClock(clock)) {
                        (clock.parent as? ViewGroup)?.let { parent ->
                            attachToClock(clock, parent)
                        }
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

    /**
     * Resolves a concrete zero-argument `onAttachedToWindow` method declared on `Clock` or its
     * non-framework subclasses, stopping strictly before [TextView], [View], and [Any].
     */
    internal fun resolveClockAttachedMethod(clockClass: Class<*>): java.lang.reflect.Method? {
        var current: Class<*>? = clockClass
        while (current != null &&
            current != TextView::class.java &&
            current != View::class.java &&
            current != Any::class.java
        ) {
            try {
                val method = current.getDeclaredMethod("onAttachedToWindow")
                if (!java.lang.reflect.Modifier.isAbstract(method.modifiers)) {
                    return method.apply { isAccessible = true }
                }
            } catch (_: NoSuchMethodException) {
                // Keep walking subclasses below TextView/View.
            }
            current = current.superclass
        }
        return null
    }

    /** Returns `true` only when the feature is enabled, display is interactive, unlocked, and online. */
    internal fun shouldPoll(): Boolean = isEnabled && isScreenOn && hasActiveNetwork && !isPausedForKeyguard

    /** Computes bytes/sec or returns `null` when elapsed time or byte delta is non-positive/invalid. */
    internal fun computeBytesPerSecond(deltaBytes: Long, deltaTimeMs: Long): Long? {
        if (deltaBytes < 0L || deltaTimeMs <= 0L) return null
        return ((deltaBytes * 1000L) / deltaTimeMs).coerceAtLeast(0L)
    }

    /** Formats a raw byte-per-second throughput into compact `B`, `K`, `M`, or `G` display tokens. */
    internal fun formatSpeedForTest(bytesPerSec: Long): String = formatSpeed(bytesPerSec)

    /** Seeds measured speeds for deterministic threshold-refresh unit tests. */
    internal fun setMeasuredSpeedsForTest(rx: Long, tx: Long) {
        lastMeasuredRxSpeed = rx
        lastMeasuredTxSpeed = tx
    }

    /** Creates and registers a [TrafficView] for deterministic visibility unit tests. */
    internal fun attachTrafficViewForTest(context: Context): View {
        val view = TrafficView(context).apply {
            visibility = if (shouldPoll()) View.VISIBLE else View.GONE
        }
        synchronized(trafficViews) {
            trafficViews.add(WeakReference(view))
        }
        return view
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
        val cm = connectivityManagerRef
        val cb = networkCallbackRef
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }.onFailure { throwable ->
                Logger.d(TAG, "Cleanup", "Network callback unregister skipped: ${throwable.message}")
            }
        }
        connectivityManagerRef = null
        networkCallbackRef = null
        SystemUiEventHub.removeScreenListener(screenListener)
        SystemUiEventHub.removeUserPresentListener(userPresentListener)
        isHooked.set(false)
        monitorsRegistered.set(false)
        isEnabled = true
        updateInterval = 1000L
        autoHideThreshold = 1024L
        fontSizeSp = 8f
        isScreenOn = true
        hasActiveNetwork = true
        isPausedForKeyguard = false
        currentTint = Color.WHITE
        forceNextUiUpdate = false
        lastMeasuredRxSpeed = 0L
        lastMeasuredTxSpeed = 0L
        cachedStartSideContentId = 0
        cachedStartSideExceptHeadsUpId = 0
        resourceIdsCached = false
        trafficViews.clear()
    }

    private fun ensureEnvironmentMonitors(context: Context) {
        if (!monitorsRegistered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        SystemUiEventHub.ensureRegistered(appCtx)
        isScreenOn = SystemUiEventHub.isScreenOn
        isPausedForKeyguard = isKeyguardLocked(appCtx)
        SystemUiEventHub.addScreenListener(screenListener)
        SystemUiEventHub.addUserPresentListener(userPresentListener)

        runCatching {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                hasActiveNetwork = cm.activeNetwork != null
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (!hasActiveNetwork) {
                            hasActiveNetwork = true
                            evaluatePollingState()
                        }
                    }

                    override fun onLost(network: Network) {
                        val stillOnline = cm.activeNetwork != null
                        if (hasActiveNetwork != stillOnline) {
                            hasActiveNetwork = stillOnline
                            evaluatePollingState()
                        }
                    }
                }
                cm.registerDefaultNetworkCallback(callback)
                connectivityManagerRef = cm
                networkCallbackRef = callback
            }
        }.onFailure { throwable ->
            // Keep polling operational when ConnectivityManager access is unavailable in restricted contexts.
            hasActiveNetwork = true
            Logger.d(TAG, "InitProbe", "Default network callback registration skipped: ${throwable.message}")
        }

        evaluatePollingState()
    }

    private fun isKeyguardLocked(context: Context): Boolean {
        val km = runCatching {
            context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        }.onFailure { throwable ->
            Logger.d(TAG, "Probe", "KeyguardManager probe failed: ${throwable.message}")
        }.getOrNull()
        return km?.isKeyguardLocked == true
    }

    private fun firstLiveView(): TrafficView? {
        synchronized(trafficViews) {
            val iterator = trafficViews.iterator()
            while (iterator.hasNext()) {
                val view = iterator.next().get()
                if (view != null) {
                    return view
                }
                iterator.remove()
            }
        }
        return null
    }

    private fun firstLiveViewContext(): Context? = firstLiveView()?.context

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
        if (!shouldPoll() || isPolling) return
        if (workerHandler == null) {
            val thread = HandlerThread("PXTK_TrafficWorker")
            thread.start()
            workerHandler = Handler(thread.looper)
        }
        val handler = workerHandler ?: return
        handler.removeCallbacks(resetAndScheduleTask)
        handler.removeCallbacks(poller)
        isPolling = true
        handler.post(resetAndScheduleTask)
    }

    @Synchronized
    private fun stopPolling() {
        isPolling = false
        workerHandler?.removeCallbacks(resetAndScheduleTask)
        workerHandler?.removeCallbacks(poller)
    }

    @Synchronized
    private fun scheduleNextPoll() {
        val handler = workerHandler ?: return
        handler.removeCallbacks(poller)
        if (isPolling && shouldPoll()) {
            handler.postDelayed(poller, updateInterval)
        }
    }

    @Synchronized
    private fun reschedulePollingIfActive() {
        if (!isPolling || !shouldPoll()) return
        val handler = workerHandler ?: return
        handler.removeCallbacks(resetAndScheduleTask)
        handler.removeCallbacks(poller)
        handler.post(resetAndScheduleTask)
    }

    private fun applyVisibilityForSpeeds(rxSpeed: Long, txSpeed: Long) {
        iterateViews { view ->
            if (!shouldPoll() || (autoHideThreshold > 0 && rxSpeed < autoHideThreshold && txSpeed < autoHideThreshold)) {
                if (view.visibility != View.GONE) view.visibility = View.GONE
            } else {
                if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
                view.setSpeeds(txSpeed, rxSpeed)
            }
        }
    }

    internal fun evaluatePollingState() {
        if (isPausedForKeyguard) {
            val probeCtx = firstLiveViewContext() ?: ProcessRuntime.currentContext
            if (probeCtx != null && !isKeyguardLocked(probeCtx)) {
                isPausedForKeyguard = false
            }
        }
        if (shouldPoll()) {
            startPolling()
            uiHandler.post {
                iterateViews { view ->
                    if (view.visibility != View.VISIBLE && autoHideThreshold == 0L) {
                        view.visibility = View.VISIBLE
                    }
                }
            }
        } else {
            stopPolling()
            uiHandler.post {
                iterateViews { view ->
                    if (view.visibility != View.GONE) {
                        view.visibility = View.GONE
                    }
                }
            }
        }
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
        if (!resourceIdsCached) {
            val res = context.resources
            val pkg = "com.android.systemui"
            cachedStartSideContentId = res.getIdentifier("status_bar_start_side_content", "id", pkg)
            cachedStartSideExceptHeadsUpId = res.getIdentifier("status_bar_start_side_except_heads_up", "id", pkg)
            resourceIdsCached = true
        }

        var current: View = clock
        var targetContainer: ViewGroup? = null

        while (current.parent is ViewGroup) {
            val parent = current.parent as ViewGroup
            val name = parent.javaClass.name
            if ((cachedStartSideContentId != 0 && parent.id == cachedStartSideContentId) ||
                (cachedStartSideExceptHeadsUpId != 0 && parent.id == cachedStartSideExceptHeadsUpId)
            ) {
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
            evaluatePollingState()
            return
        }

        val trafficView = TrafficView(context).apply {
            tag = "pixeltweaks_traffic"
            visibility = if (shouldPoll()) View.VISIBLE else View.GONE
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
        evaluatePollingState()
        Logger.i(TAG, "Success", "Precision-injected to ${container.javaClass.simpleName}")
    }

    private fun applyTint(tint: Int) {
        currentTint = tint
        uiHandler.post { iterateViews { it.updateColor(currentTint) } }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun formatSpeed(bytesPerSec: Long): String {
        return when {
            bytesPerSec >= GB -> formatValue(bytesPerSec, GB, "G")
            bytesPerSec >= MB -> formatValue(bytesPerSec, MB, "M")
            bytesPerSec >= KB -> formatValue(bytesPerSec, KB, "K")
            else -> "$bytesPerSec B"
        }
    }

    private fun formatValue(bytes: Long, unit: Long, suffix: String): String {
        val integral = bytes / unit
        return if (integral >= 10) {
            "$integral$suffix"
        } else {
            val decimal = ((bytes * 10) / unit) % 10
            "$integral.$decimal$suffix"
        }
    }

    @SuppressLint("ViewConstructor")
    private class TrafficView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            // Use tabular numerals so per-second digit changes do not shift horizontal metrics.
            fontFeatureSettings = "tnum"
        }

        private var txText = "0 B"
        private var rxText = "0 B"
        private var fontSizePx = 0f
        private var cachedWidthPx = 0

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            updateColor(StatusBarTintManager.currentTint)
            evaluatePollingState()
        }

        fun updateStyle(sizeSp: Float, color: Int) {
            fontSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
            paint.textSize = fontSizePx
            paint.color = color
            recomputeBaselineWidth()
            requestLayout()
            invalidate()
        }

        fun updateColor(color: Int) {
            if (paint.color == color) return
            paint.color = color
            invalidate()
        }

        fun updateFontSize(sizeSp: Float) {
            fontSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
            paint.textSize = fontSizePx
            recomputeBaselineWidth()
            requestLayout()
            invalidate()
        }

        fun setSpeeds(tx: Long, rx: Long) {
            val nextTx = formatSpeed(tx)
            val nextRx = formatSpeed(rx)
            if (nextTx == txText && nextRx == rxText) return
            txText = nextTx
            rxText = nextRx
            val neededWidth = (maxOf(paint.measureText(txText), paint.measureText(rxText)).toInt()) + 8
            if (neededWidth > cachedWidthPx || width == 0) {
                cachedWidthPx = maxOf(cachedWidthPx, neededWidth)
                requestLayout()
            }
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (cachedWidthPx <= 0) {
                recomputeBaselineWidth()
            }
            val currentTextWidth = (maxOf(paint.measureText(txText), paint.measureText(rxText)).toInt()) + 8
            cachedWidthPx = maxOf(cachedWidthPx, currentTextWidth)
            val fm = paint.fontMetrics
            val fontHeight = fm.descent - fm.ascent
            setMeasuredDimension(cachedWidthPx, (fontHeight * 2.2).toInt())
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

        private fun recomputeBaselineWidth() {
            val maxSampleWidth = maxOf(
                paint.measureText("888 B"),
                paint.measureText("888K"),
                paint.measureText("88.8M"),
            )
            cachedWidthPx = maxSampleWidth.toInt() + 8
        }
    }
}
