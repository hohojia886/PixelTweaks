@file:Suppress("DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.battery

import android.content.res.Resources
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.SpannedString
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Injects and manages the custom right-side battery percentage [TextView] across StatusBar and Keyguard
 * on Android 17 CP3A/CP4A layouts.
 *
 * Clones the system Clock typeface/textSize, scales the trailing `%` symbol slightly smaller
 * for balanced typography, prevents duplicate injection across container relayouts,
 * and coordinates atomic same-frame visibility transitions with Compose recomposition.
 *
 * @param logTag Logger subsystem tag.
 * @param viewTag Unique tag applied to injected percentage [TextView] instances.
 * @param mainHandler Main-looper [Handler] for thread-safe UI updates.
 * @param isEnabledProvider Supplies whether status bar battery percentage display is enabled.
 * @param percentTextProvider Supplies the current formatted percentage string.
 * @param textColorProvider Supplies the current effective ARGB text color.
 * @param featureName Stable feature name used to share a [FeatureHealthGuard] circuit handle.
 */
internal class BatteryPercentViewInjector(
    private val logTag: String,
    private val viewTag: String,
    private val mainHandler: Handler,
    private val isEnabledProvider: () -> Boolean,
    private val percentTextProvider: () -> String,
    private val textColorProvider: () -> Int,
    private val featureName: String = "BatteryPercent",
) {

    internal companion object {
        /** Relative font scale applied strictly to the `%` symbol (~1 visual step smaller than digits). */
        internal const val PERCENT_SYMBOL_RELATIVE_SIZE = 0.8f
    }

    internal val trackedPercentTextViews = Collections.synchronizedList(mutableListOf<WeakReference<TextView>>())
    internal val pendingPercentVisibilitySync = AtomicBoolean(false)
    @Volatile private var cachedFormattedPercent: Pair<String, CharSequence>? = null

    private var resIdsCached = false
    private var cachedSystemIconsContainerId = 0
    private var cachedSystemIconsId = 0
    private var cachedEndSideContentId = 0
    private var cachedEndSideContainerId = 0
    private var cachedStatusIconAreaId = 0
    private var cachedKeyguardHeaderId = 0
    private var cachedClockId = 0
    private var cachedIconPaddingId = 0

    /**
     * Hooks Status Bar and Keyguard container lifecycle methods to inject the percentage [TextView].
     *
     * @param module Active libxposed [XposedModule] instance.
     * @param classLoader SystemUI [ClassLoader].
     */
    fun installHooks(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(featureName)
        val candidateClasses = listOf(
            "com.android.systemui.statusbar.phone.PhoneStatusBarView",
            "com.android.systemui.statusbar.phone.PhoneStatusBarViewController",
            "com.android.systemui.statusbar.phone.fragment.CollapsedStatusBarFragment",
            "com.android.systemui.statusbar.phone.KeyguardStatusBarView",
            "com.android.systemui.statusbar.phone.KeyguardStatusBarViewController",
        )

        candidateClasses.forEach { className ->
            runCatching {
                val clazz = classLoader.loadClass(className)
                val targetMethods = listOf("onFinishInflate", "onViewAttached", "onViewCreated")

                clazz.declaredMethods.filter { it.name in targetMethods }.forEach { method ->
                    module.hookAfterGuarded(method, health) { chain, _ ->
                        when (val targetObj = chain.thisObject) {
                            is ViewGroup -> injectTextViewToFarRight(targetObj)
                            else -> runCatching {
                                val mViewField = findField(targetObj.javaClass, "mView")
                                    ?: targetObj.javaClass.declaredFields.find {
                                        View::class.java.isAssignableFrom(it.type)
                                    }?.apply { isAccessible = true }
                                mViewField?.get(targetObj) as? ViewGroup
                            }.onFailure { e ->
                                Logger.d(logTag, "Probe", "No ViewGroup field resolved on $className: ${e.message}")
                            }.getOrNull()?.let { group ->
                                injectTextViewToFarRight(group)
                            }
                        }
                    }
                }
            }.onFailure { e ->
                if (e is ClassNotFoundException) {
                    Logger.d(logTag, "Probe", "Skipping unavailable candidate class: $className")
                } else {
                    Logger.e(logTag, "ViewInjection", "Failed to hook $className for view injection", e)
                }
            }
        }
    }

    /**
     * Injects (or refreshes) the right-side battery percentage [TextView] inside [rootGroup].
     *
     * @param rootGroup Inflated status bar or keyguard root [ViewGroup].
     */
    fun injectTextViewToFarRight(rootGroup: ViewGroup) {
        ProcessRuntime.notifyContextAvailable(rootGroup.context)
        rootGroup.post {
            runCatching {
                val context = rootGroup.context
                val res = context.resources
                ensureResourceIdsCached(res)

                val systemIconsContainer = if (cachedSystemIconsContainerId > 0) rootGroup.findViewById(cachedSystemIconsContainerId) as? ViewGroup else null
                val systemIconsGroup = if (cachedSystemIconsId > 0) rootGroup.findViewById(cachedSystemIconsId) as? ViewGroup else null
                val endSideContent = if (cachedEndSideContentId > 0) rootGroup.findViewById(cachedEndSideContentId) as? ViewGroup else null
                val endSideContainer = if (cachedEndSideContainerId > 0) rootGroup.findViewById(cachedEndSideContainerId) as? ViewGroup else null
                val statusIconArea = if (cachedStatusIconAreaId > 0) rootGroup.findViewById(cachedStatusIconAreaId) as? ViewGroup else null

                val isKeyguard = rootGroup.javaClass.simpleName.contains("Keyguard", ignoreCase = true) ||
                    (cachedKeyguardHeaderId > 0 && rootGroup.id == cachedKeyguardHeaderId)

                val targetContainer = when {
                    isKeyguard && statusIconArea != null -> statusIconArea
                    systemIconsContainer != null && (systemIconsGroup == null || systemIconsGroup.isGone) -> systemIconsContainer
                    endSideContent != null && (systemIconsGroup == null || systemIconsGroup.isGone) -> endSideContent
                    systemIconsGroup != null && systemIconsGroup.visibility != View.GONE -> systemIconsGroup
                    systemIconsContainer != null -> systemIconsContainer
                    endSideContent != null -> endSideContent
                    endSideContainer != null -> endSideContainer
                    else -> rootGroup
                }

                // Keep end-side system icon parent container visible on unlocked StatusBar
                if (!isKeyguard && endSideContent != null && rootGroup.isVisible) {
                    for (i in 0 until endSideContent.childCount) {
                        val child = endSideContent.getChildAt(i) ?: continue
                        val cName = child.javaClass.name
                        if (cName.contains("LinearLayout") || (cachedSystemIconsId > 0 && child.id == cachedSystemIconsId)) {
                            if (child.visibility != View.VISIBLE || child.alpha != 1.0f) {
                                child.visibility = View.VISIBLE
                                child.alpha = 1.0f
                            }
                        }
                    }
                }

                // Search the entire status bar root so container shifts never create a duplicate TextView.
                var textView = rootGroup.findViewWithTag<TextView>(viewTag)
                if (textView == null) {
                    val lp = when (targetContainer) {
                        is LinearLayout -> LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        is FrameLayout -> FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        }
                        else -> ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    }

                    textView = TextView(context).apply {
                        tag = viewTag
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textColorProvider())

                        val paddingStartPx = if (isKeyguard) {
                            (resources.displayMetrics.density * 2f).toInt()
                        } else {
                            getNativeIconPaddingPx(res, resources.displayMetrics.density)
                        }

                        setPadding(paddingStartPx, 0, 0, 0)
                        layoutParams = lp
                    }

                    targetContainer.addView(textView)
                    Logger.i(logTag, "Injection", "Injected right-side battery percent TextView into container: ${targetContainer.javaClass.simpleName}")
                }

                val clockView = (if (cachedClockId > 0) rootGroup.findViewById(cachedClockId) as? TextView else null)
                    ?: findClockInGroup(rootGroup)

                if (clockView != null) {
                    runCatching {
                        textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, clockView.textSize)
                        textView.typeface = clockView.typeface
                        textView.letterSpacing = clockView.letterSpacing
                        textView.includeFontPadding = clockView.includeFontPadding
                        Logger.i(logTag, "Injection", "Copied exact style from Clock: sizePx=${clockView.textSize}")
                    }.onFailure { e ->
                        Logger.e(logTag, "Injection", "Failed to copy Clock style", e)
                    }
                } else {
                    textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    textView.typeface = Typeface.DEFAULT_BOLD
                    Logger.i(logTag, "Injection", "Clock View not found, applied keyguard fallback font style (14sp BOLD)")
                }

                synchronized(trackedPercentTextViews) {
                    if (trackedPercentTextViews.none { it.get() == textView }) {
                        trackedPercentTextViews.add(WeakReference(textView))
                    }
                }

                textView.text = formatPercentText(percentTextProvider())
                textView.setTextColor(textColorProvider())
                textView.visibility = if (isEnabledProvider()) View.VISIBLE else View.GONE
            }.onFailure { e ->
                Logger.e(logTag, "Injection", "Failed during TextView injection sequence", e)
            }
        }
    }

    /**
     * Formats [rawText] so any `%` symbol renders one visual step smaller than the leading digits
     * (`0.8x` relative size), while caching the immutable result for repeated assignments.
     *
     * @param rawText Plain percentage text such as `"85%"`.
     * @return Formatted [CharSequence] with [RelativeSizeSpan] on `%`, or [rawText] if absent.
     */
    internal fun formatPercentText(rawText: String): CharSequence {
        val cached = cachedFormattedPercent
        if (cached != null && cached.first == rawText) {
            return cached.second
        }
        val percentIndex = rawText.indexOf('%')
        val formatted: CharSequence = if (percentIndex >= 0) {
            val spannable = SpannableString(rawText)
            spannable.setSpan(
                RelativeSizeSpan(PERCENT_SYMBOL_RELATIVE_SIZE),
                percentIndex,
                percentIndex + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            SpannedString(spannable)
        } else {
            rawText
        }
        cachedFormattedPercent = rawText to formatted
        return formatted
    }

    /**
     * Updates text content and color across all tracked percentage [TextView]s.
     *
     * @param text Formatted percentage string (e.g. `"85%"`).
     * @param color Effective ARGB text color.
     */
    fun updatePercentText(text: String, color: Int) {
        val formattedText = formatPercentText(text)
        runOnMainThread {
            val syncPending = pendingPercentVisibilitySync.get()
            val targetVisibility = if (isEnabledProvider()) View.VISIBLE else View.GONE
            synchronized(trackedPercentTextViews) {
                val iterator = trackedPercentTextViews.iterator()
                while (iterator.hasNext()) {
                    val tv = iterator.next().get()
                    if (tv != null) {
                        tv.text = formattedText
                        tv.setTextColor(color)
                        if (!syncPending && tv.visibility != targetVisibility) {
                            tv.visibility = targetVisibility
                        }
                    } else {
                        iterator.remove()
                    }
                }
            }
        }
    }

    /**
     * Applies updated text color across all tracked percentage [TextView]s.
     *
     * @param color Effective ARGB text color.
     */
    fun updatePercentTextColors(color: Int) {
        runOnMainThread {
            synchronized(trackedPercentTextViews) {
                val iterator = trackedPercentTextViews.iterator()
                while (iterator.hasNext()) {
                    val tv = iterator.next().get()
                    if (tv != null) {
                        tv.setTextColor(color)
                    } else {
                        iterator.remove()
                    }
                }
            }
        }
    }

    /**
     * Synchronizes percentage [TextView] visibility with stock Compose battery suppression.
     * Defers TextView visibility until the same VSync animation frame as Compose recomposition
     * so the icon swap commits atomically without horizontal bounce.
     *
     * @param hasComposeBridge True when the Compose recomposition bridge is initialized.
     * @param refreshStockBattery Callback triggering Compose recomposition / stock refresh.
     */
    fun updateViewVisibility(hasComposeBridge: Boolean, refreshStockBattery: () -> Unit) {
        runOnMainThread {
            if (hasComposeBridge) {
                pendingPercentVisibilitySync.set(true)
                refreshStockBattery()
                // Safety fallback on the same VSync phase if no UnifiedBattery composable is attached.
                runCatching {
                    Choreographer.getInstance().postFrameCallback {
                        flushPendingVisibility()
                    }
                }.onFailure { e ->
                    Logger.d(logTag, "Visibility", "Choreographer frame callback unavailable, falling back to mainHandler: ${e.message}")
                    mainHandler.post { flushPendingVisibility() }
                }
            } else {
                pendingPercentVisibilitySync.set(false)
                applyPercentTextViewVisibility()
                refreshStockBattery()
            }
        }
    }

    /**
     * Flushes a deferred percentage [TextView] visibility update if pending.
     * Invoked inside Compose's `UnifiedBattery` recomposition pass or the single-frame Choreographer fallback.
     */
    fun flushPendingVisibility() {
        if (pendingPercentVisibilitySync.compareAndSet(true, false)) {
            runOnMainThread {
                applyPercentTextViewVisibility()
            }
        }
    }

    /**
     * Executes [action] immediately when already on the main looper, or posts it to [mainHandler].
     *
     * @param action Main-thread UI action.
     */
    internal fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun applyPercentTextViewVisibility() {
        val targetVisibility = if (isEnabledProvider()) View.VISIBLE else View.GONE
        synchronized(trackedPercentTextViews) {
            val iterator = trackedPercentTextViews.iterator()
            while (iterator.hasNext()) {
                val tv = iterator.next().get()
                if (tv != null) {
                    if (tv.visibility != targetVisibility) {
                        tv.visibility = targetVisibility
                    }
                } else {
                    iterator.remove()
                }
            }
        }
    }

    private fun findClockInGroup(group: ViewGroup): TextView? {
        runCatching {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i) ?: continue
                if (child is TextView && (child.javaClass.name.contains("Clock") || child.javaClass.simpleName.contains("Clock"))) {
                    return child
                }
                if (child is ViewGroup) {
                    val found = findClockInGroup(child)
                    if (found != null) return found
                }
            }
        }.onFailure { e ->
            Logger.e(logTag, "ClockProbe", "Failed while searching for Clock view", e)
        }
        return null
    }

    private fun ensureResourceIdsCached(res: Resources) {
        if (resIdsCached) return
        val pkg = "com.android.systemui"
        cachedSystemIconsContainerId = res.getIdentifier("system_icons_container", "id", pkg)
        cachedSystemIconsId = res.getIdentifier("system_icons", "id", pkg)
        cachedEndSideContentId = res.getIdentifier("status_bar_end_side_content", "id", pkg)
        cachedEndSideContainerId = res.getIdentifier("status_bar_end_side_container", "id", pkg)
        cachedStatusIconAreaId = res.getIdentifier("status_icon_area", "id", pkg)
        cachedKeyguardHeaderId = res.getIdentifier("keyguard_header", "id", pkg)
        cachedClockId = res.getIdentifier("clock", "id", pkg)
        cachedIconPaddingId = res.getIdentifier("status_bar_icon_drawing_padding", "dimen", pkg)
            .takeIf { it > 0 }
            ?: res.getIdentifier("signal_cluster_battery_padding", "dimen", pkg)
        resIdsCached = true
    }

    private fun getNativeIconPaddingPx(res: Resources, density: Float): Int {
        ensureResourceIdsCached(res)
        return if (cachedIconPaddingId > 0) {
            runCatching { res.getDimensionPixelSize(cachedIconPaddingId) }.getOrDefault((density * 6f).toInt())
        } else {
            (density * 6f).toInt()
        }
    }
}
