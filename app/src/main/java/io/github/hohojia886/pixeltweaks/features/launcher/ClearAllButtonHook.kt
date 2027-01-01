@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi", "SetTextI18n", "UseCompatLoadingForDrawables")

package io.github.hohojia886.pixeltweaks.features.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookAfterGuarded
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Injects a persistent "Clear all" action button into the Pixel Launcher Overview / Recents action bar.
 *
 * In Phone mode, clones the exact background, margins, and text style of the stock "Screenshot" action button.
 * In Tablet mode (`sw >= 600dp`), renders a floating rounded pill container fixed at the bottom-right corner.
 */
object ClearAllButtonHook : FeatureHook {

    override val name = "ClearAllButton"
    override val targets = setOf(ProcessTarget.LAUNCHER)

    private const val TAG = "ClearAll"

    private val isHooked = AtomicBoolean(false)
    private val clearAllButtonRefs = Collections.synchronizedList(mutableListOf<WeakReference<TextView>>())
    @Volatile internal var isEnabled = true
    private var dismissAllTasksMethod: Method? = null
    private var cachedPackageName: String? = null
    private var cachedScreenshotId = 0
    private var cachedSelectId = 0
    private var cachedIconId = 0
    private var cachedClearAllText = "Clear all"

    /**
     * Installs Recents / Overview action bar hooks inside the Launcher process.
     *
     * @param ctx Active Launcher [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "ClearAllButtonHook already installed in ${ctx.packageName}")
            return
        }
        val health = FeatureHealthGuard.handleFor(name)
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Init", "Initializing ClearAllButtonHook (enabled=$isEnabled)")

        ctx.settings.observe(setOf(PreferenceKeys.ENABLE_CLEAR_ALL)) {
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Setting [enable_clear_all] updated to $isEnabled")
            iterateButtons { button ->
                button.post { updateButtonVisibility() }
            }
        }

        runCatching {
            val recentsViewClass = ctx.classLoader.loadClass("com.android.quickstep.views.RecentsView")
            val actionsViewClass = ctx.classLoader.loadClass("com.android.quickstep.views.OverviewActionsView")

            dismissAllTasksMethod = (findMethod(recentsViewClass, "dismissAllTasks", View::class.java)
                ?: findMethod(recentsViewClass, "dismissAllTasks"))?.apply { isAccessible = true }

            resolveMethodBeforeView(recentsViewClass, "setVisibility", Int::class.javaPrimitiveType!!)?.let { method ->
                ctx.module.hookAfterGuarded(method, health) { chain, _ ->
                    if (!recentsViewClass.isInstance(chain.thisObject)) return@hookAfterGuarded
                    val visibility = chain.args.getOrNull(0) as? Int ?: return@hookAfterGuarded
                    updateButtonVisibility(visibility)
                }
            }

            resolveMethodBeforeView(actionsViewClass, "onFinishInflate")?.let { method ->
                ctx.module.hookAfterGuarded(method, health) { chain, _ ->
                    val parent = chain.thisObject as? FrameLayout ?: return@hookAfterGuarded
                    if (!actionsViewClass.isInstance(parent)) return@hookAfterGuarded
                    ProcessRuntime.notifyContextAvailable(parent.context)
                    injectButton(parent, recentsViewClass)
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "Launcher Recents classes absent in ClassLoader: ${e.message}")
            } else {
                Logger.e(TAG, "Error", "Hook failed", e)
            }
        }
    }

    /**
     * Resolves a concrete declared method on [clazz] or its non-framework subclasses, stopping
     * strictly before [FrameLayout], [ViewGroup], [View], and [Any] so hooks never escalate to base views.
     */
    internal fun resolveMethodBeforeView(
        clazz: Class<*>,
        name: String,
        vararg paramTypes: Class<*>,
    ): Method? {
        var current: Class<*>? = clazz
        while (current != null &&
            current != FrameLayout::class.java &&
            current != ViewGroup::class.java &&
            current != View::class.java &&
            current != Any::class.java
        ) {
            try {
                val method = current.getDeclaredMethod(name, *paramTypes)
                if (!Modifier.isAbstract(method.modifiers)) {
                    return method.apply { isAccessible = true }
                }
            } catch (_: NoSuchMethodException) {
                // Keep walking subclasses below FrameLayout/ViewGroup/View.
            }
            current = current.superclass
        }
        return null
    }

    /** Updates volatile state from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL)
    }

    /** Checks whether display smallest width meets tablet layout threshold (`>= 600dp`). Exposed for tests. */
    internal fun isTabletMode(context: Context): Boolean =
        context.resources.configuration.smallestScreenWidthDp >= 600

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = true
        clearAllButtonRefs.clear()
        dismissAllTasksMethod = null
        cachedPackageName = null
        cachedScreenshotId = 0
        cachedSelectId = 0
        cachedIconId = 0
        cachedClearAllText = "Clear all"
    }

    private fun ensureLauncherResourcesCached(context: Context) {
        val pkg = context.packageName
        if (cachedPackageName == pkg) return
        val res = context.resources
        cachedScreenshotId = res.getIdentifier("action_screenshot", "id", pkg)
        cachedSelectId = res.getIdentifier("action_select", "id", pkg)
        val clearAllStrId = res.getIdentifier("recents_clear_all", "string", pkg)
            .let { if (it == 0) res.getIdentifier("clear_all", "string", "android") else it }
        cachedClearAllText = if (clearAllStrId != 0) {
            runCatching { res.getString(clearAllStrId) }.getOrNull() ?: "Clear all"
        } else {
            "Clear all"
        }
        cachedIconId = res.getIdentifier("ic_close", "drawable", "android")
            .let { if (it == 0) res.getIdentifier("ic_delete", "drawable", "android") else it }
        cachedPackageName = pkg
    }

    private fun iterateButtons(action: (TextView) -> Unit) {
        synchronized(clearAllButtonRefs) {
            val iterator = clearAllButtonRefs.iterator()
            while (iterator.hasNext()) {
                val button = iterator.next().get()
                if (button == null) {
                    iterator.remove()
                } else {
                    action(button)
                }
            }
        }
    }

    private fun injectButton(parent: FrameLayout, recentsViewClass: Class<*>) {
        val context = parent.context
        val existing = parent.findViewWithTag<TextView>("pxtk_clear_all")
        if (existing != null) {
            synchronized(clearAllButtonRefs) {
                if (clearAllButtonRefs.none { it.get() == existing }) {
                    clearAllButtonRefs.add(WeakReference(existing))
                }
            }
            return
        }

        ensureLauncherResourcesCached(context)
        val isTablet = isTabletMode(context)
        val res = context.resources
        val screenshotBtn = if (cachedScreenshotId != 0) parent.findViewById<View>(cachedScreenshotId) else null
        val selectBtn = if (cachedSelectId != 0) parent.findViewById<View>(cachedSelectId) else null

        val usePillStyle = isTablet || (screenshotBtn !is TextView)

        val button = TextView(context).apply {
            tag = "pxtk_clear_all"
            text = cachedClearAllText
            gravity = Gravity.CENTER
            isAllCaps = false

            if (!usePillStyle) {
                background = screenshotBtn.background?.constantState?.newDrawable()?.mutate()
                setTextColor(screenshotBtn.textColors)
                typeface = screenshotBtn.typeface
                setTextSize(TypedValue.COMPLEX_UNIT_PX, screenshotBtn.textSize)
                setPadding(screenshotBtn.paddingLeft, screenshotBtn.paddingTop, screenshotBtn.paddingRight, screenshotBtn.paddingBottom)
                minHeight = screenshotBtn.minHeight
                minWidth = screenshotBtn.minWidth
                minimumHeight = screenshotBtn.minimumHeight
                minimumWidth = screenshotBtn.minimumWidth
                includeFontPadding = screenshotBtn.includeFontPadding
                compoundDrawablePadding = screenshotBtn.compoundDrawablePadding

                if (cachedIconId != 0) {
                    val icon = ResourcesCompat.getDrawable(res, cachedIconId, context.theme)?.mutate()
                    icon?.let {
                        val size = (textSize * 1.2).toInt()
                        it.setBounds(0, 0, size, size)
                        it.setTintList(screenshotBtn.textColors)
                        setCompoundDrawablesRelative(it, null, null, null)
                    }
                }
            } else {
                setTextColor(Color.WHITE)
                textSize = 14f
                elevation = 10f
                setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12))
                background = GradientDrawable().apply {
                    setColor(Color.argb(170, 60, 60, 60))
                    cornerRadius = dp(context, 22).toFloat()
                }
            }

            setOnClickListener { v ->
                Logger.i(TAG, "Action", "Clear All button clicked")
                val recentsView = findRecentsView(v, recentsViewClass)
                if ((recentsView != null) && (dismissAllTasksMethod != null)) {
                    runCatching {
                        if (dismissAllTasksMethod!!.parameterCount == 1) {
                            dismissAllTasksMethod!!.invoke(recentsView, v)
                        } else {
                            dismissAllTasksMethod!!.invoke(recentsView)
                        }
                        Logger.i(TAG, "Success", "Tasks dismissed")
                    }.onFailure { e ->
                        Logger.e(TAG, "Error", "Failed to invoke dismissAllTasks", e)
                    }
                }
            }
        }

        if (usePillStyle) {
            val lp = parent.layoutParams
            if ((lp != null) && (lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                parent.layoutParams = lp
            }
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(context, 16)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            parent.addView(button, params)
            Logger.i(TAG, "Success", "Button integrated with tablet layout (sw=${context.resources.configuration.smallestScreenWidthDp}dp)")
        } else {
            val container = (selectBtn?.parent as? ViewGroup) ?: parent
            if ((container is FrameLayout) || (container is LinearLayout)) {
                val lp = container.layoutParams
                if ((lp != null) && (lp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    container.layoutParams = lp
                }
            }

            val params = if (selectBtn != null) {
                val oldParams = selectBtn.layoutParams
                if (oldParams is ViewGroup.MarginLayoutParams) {
                    val newParams = runCatching {
                        oldParams.javaClass.getConstructor(Int::class.java, Int::class.java)
                            .newInstance(ViewGroup.LayoutParams.WRAP_CONTENT, oldParams.height) as ViewGroup.MarginLayoutParams
                    }.onFailure { e ->
                        Logger.e(TAG, "Error", "Failed to instantiate MarginLayoutParams via reflection", e)
                    }.getOrElse {
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, oldParams.height)
                    }
                    val targetMargin = if (oldParams.marginStart > 0) oldParams.marginStart else dp(context, 8)
                    newParams.setMargins(targetMargin, oldParams.topMargin, 0, oldParams.bottomMargin)
                    (newParams as? FrameLayout.LayoutParams)?.gravity = (oldParams as? FrameLayout.LayoutParams)?.gravity ?: Gravity.CENTER_VERTICAL
                    newParams
                } else {
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        marginStart = dp(context, 8)
                    }
                }
            } else {
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    marginEnd = dp(context, 16)
                }
            }

            container.addView(button, params)
            Logger.i(TAG, "Success", "Button integrated with style from [action_screenshot]")
        }

        synchronized(clearAllButtonRefs) {
            clearAllButtonRefs.add(WeakReference(button))
        }
        button.visibility = if (isEnabled && parent.isVisible) View.VISIBLE else View.GONE
    }

    private fun findRecentsView(view: View, recentsViewClass: Class<*>): Any? {
        var current: View? = view
        while (current != null) {
            if (recentsViewClass.isInstance(current)) return current
            val parent = current.parent
            (parent as? ViewGroup)?.let { group ->
                for (i in 0 until group.childCount) {
                    val child = group.getChildAt(i)
                    if (recentsViewClass.isInstance(child)) return child
                }
            }
            current = parent as? View
        }
        return null
    }

    private fun updateButtonVisibility(systemVisibility: Int? = null) {
        iterateButtons { button ->
            val visibility = systemVisibility ?: (button.parent as? View)?.visibility ?: View.VISIBLE
            val targetVisibility = if (isEnabled && (visibility == View.VISIBLE)) View.VISIBLE else View.GONE
            if (button.visibility != targetVisibility) {
                button.visibility = targetVisibility
            }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
