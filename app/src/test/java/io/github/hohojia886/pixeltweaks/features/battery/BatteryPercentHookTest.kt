package io.github.hohojia886.pixeltweaks.features.battery

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.ref.WeakReference
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatteryPercentHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        BatteryPercentHook.resetForTest()
        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)

        BatteryPercentHook.isEnabled = false
        BatteryPercentHook.viewInjector.pendingPercentVisibilitySync.set(false)
        BatteryPercentHook.viewInjector.trackedPercentTextViews.clear()
        BatteryPercentHook.suppressor.clearShadeHeaderTracking()
        BatteryPercentHook.stateController.resetForTest()
    }

    @Test
    fun testSettingsBroadcastUpdatesEnabledState() {
        BatteryPercentHook.onHook(HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
            }
        )
        assertTrue(BatteryPercentHook.isEnabled)
    }

    @Test
    fun testStockBatteryViewTracking() {
        val testView = View(ApplicationProvider.getApplicationContext())
        assertFalse(BatteryPercentHook.suppressor.isStockBatteryView(testView))
        BatteryPercentHook.suppressor.markAsStockBatteryView(testView)
        assertTrue(BatteryPercentHook.suppressor.isStockBatteryView(testView))
    }

    @Test
    fun testNoDuplicateTextViewInjection() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = LinearLayout(activity)
        activity.setContentView(root)

        BatteryPercentHook.viewInjector.injectTextViewToFarRight(root)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        BatteryPercentHook.viewInjector.injectTextViewToFarRight(root)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        var taggedCount = 0
        for (i in 0 until root.childCount) {
            if (root.getChildAt(i).tag == BatteryPercentHook.VIEW_TAG) {
                taggedCount++
            }
        }
        assertTrue(taggedCount == 1, "Expected exactly 1 injected battery percent TextView, got $taggedCount")
    }

    @Test
    fun testRedundantSettingsSyncDoesNotTriggerRecomposition() {
        BatteryPercentHook.onHook(HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        val initialVersion = BatteryPercentHook.composeBridge.currentVersion
        val enableIntent = Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
            putExtra(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
        }

        ModuleSettings.applyBroadcast(enableIntent)
        val afterFirstSync = BatteryPercentHook.composeBridge.currentVersion
        assertTrue(afterFirstSync == initialVersion + 1, "Expected version to increment once on state change")

        ModuleSettings.applyBroadcast(enableIntent)
        ModuleSettings.applyBroadcast(enableIntent)
        assertTrue(BatteryPercentHook.composeBridge.currentVersion == afterFirstSync, "Expected no recomposition on redundant full syncs")
    }

    @Test
    fun testAtomicSameFrameVisibilitySync() {
        BatteryPercentHook.composeBridge.initialize(javaClass.classLoader!!)

        val tv = TextView(ApplicationProvider.getApplicationContext()).apply {
            visibility = View.GONE
        }
        BatteryPercentHook.viewInjector.trackedPercentTextViews.add(WeakReference(tv))

        BatteryPercentHook.isEnabled = true
        BatteryPercentHook.updateViewVisibility()
        assertTrue(tv.visibility == View.GONE)

        BatteryPercentHook.viewInjector.flushPendingVisibility()
        assertTrue(tv.visibility == View.VISIBLE)

        BatteryPercentHook.isEnabled = false
        BatteryPercentHook.updateViewVisibility()
        assertTrue(tv.visibility == View.VISIBLE)

        BatteryPercentHook.viewInjector.flushPendingVisibility()
        assertTrue(tv.visibility == View.GONE)
    }

    @Test
    fun testShadeHeaderBatteryBypassPreservesQsAndSuppressesStatusBar() {
        val suppressor = BatteryPercentHook.suppressor
        val qsBatteryViewModel = Any()
        val statusBarBatteryViewModel = Any()

        assertFalse(suppressor.shouldBypassForShadeHeader(statusBarBatteryViewModel))
        assertFalse(suppressor.shouldBypassForShadeHeader(qsBatteryViewModel))

        val bypassedInScope = suppressor.withShadeHeaderScope {
            assertTrue(suppressor.shouldBypassForShadeHeader(null))
            suppressor.shouldBypassForShadeHeader(qsBatteryViewModel)
        }
        assertTrue(bypassedInScope)

        assertTrue(suppressor.shouldBypassForShadeHeader(qsBatteryViewModel))
        assertFalse(suppressor.shouldBypassForShadeHeader(statusBarBatteryViewModel))
        assertFalse(suppressor.shouldBypassForShadeHeader(null))
    }

    @Test
    fun testShadeHeaderMethodNameMatchersHandleMangling() {
        val suppressor = BatteryPercentHook.suppressor

        assertTrue(suppressor.isBatteryWithEstimateMethodName("BatteryWithEstimate"))
        assertTrue(suppressor.isBatteryWithEstimateMethodName("BatteryWithEstimate-FU0evQE"))
        assertTrue(suppressor.isBatteryWithEstimateMethodName("BatteryWithEstimate\$default"))
        assertFalse(suppressor.isBatteryWithEstimateMethodName("UnifiedBattery"))

        assertTrue(suppressor.isShadeHeaderBatteryInfoMethodName("BatteryInfo"))
        assertTrue(suppressor.isShadeHeaderBatteryInfoMethodName("BatteryInfo-FHprtrg"))
        assertTrue(suppressor.isShadeHeaderBatteryInfoMethodName("BatteryInfo\$default"))
        assertFalse(suppressor.isShadeHeaderBatteryInfoMethodName("CollapsedShadeHeader"))
    }

    @Test
    fun testChargingPulseAnimationRespectsFeatureToggleAndScreenState() {
        io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.resetForTest()
        val appCtx = ApplicationProvider.getApplicationContext<android.content.Context>()
        BatteryPercentHook.isEnabled = false
        BatteryPercentHook.stateController.registerReceiver(appCtx)

        val chargingState = io.github.hohojia886.pixeltweaks.core.system.SystemBatteryState(
            level = 55,
            isCharging = true,
            status = android.os.BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = android.os.BatteryManager.BATTERY_PLUGGED_AC,
        )
        BatteryPercentHook.stateController.handleBatteryState(chargingState, forcePulseSync = true)
        assertFalse(BatteryPercentHook.stateController.isPulsingForTest)

        BatteryPercentHook.isEnabled = true
        BatteryPercentHook.stateController.syncAnimationState()
        assertTrue(BatteryPercentHook.stateController.isPulsingForTest)

        io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.dispatchScreenStateForTest(false)
        assertFalse(BatteryPercentHook.stateController.isPulsingForTest)
        io.github.hohojia886.pixeltweaks.core.system.SystemUiEventHub.resetForTest()
    }

    @Test
    fun testPercentSymbolScaledDownRelativeToDigits() {
        val injector = BatteryPercentHook.viewInjector

        val formatted85 = injector.formatPercentText("85%") as android.text.Spanned
        kotlin.test.assertEquals("85%", formatted85.toString())
        val spans85 = formatted85.getSpans(0, formatted85.length, android.text.style.RelativeSizeSpan::class.java)
        kotlin.test.assertEquals(1, spans85.size)
        kotlin.test.assertEquals(BatteryPercentViewInjector.PERCENT_SYMBOL_RELATIVE_SIZE, spans85[0].sizeChange)
        kotlin.test.assertEquals(2, formatted85.getSpanStart(spans85[0]))
        kotlin.test.assertEquals(3, formatted85.getSpanEnd(spans85[0]))

        val formatted100 = injector.formatPercentText("100%") as android.text.Spanned
        val spans100 = formatted100.getSpans(0, formatted100.length, android.text.style.RelativeSizeSpan::class.java)
        kotlin.test.assertEquals(1, spans100.size)
        kotlin.test.assertEquals(3, formatted100.getSpanStart(spans100[0]))
        kotlin.test.assertEquals(4, formatted100.getSpanEnd(spans100[0]))

        val emptyFormatted = injector.formatPercentText("")
        assertFalse(emptyFormatted is android.text.Spanned)
        val noPercentFormatted = injector.formatPercentText("85")
        assertFalse(noPercentFormatted is android.text.Spanned)

        val trackedTv = TextView(ApplicationProvider.getApplicationContext())
        injector.trackedPercentTextViews.add(WeakReference(trackedTv))
        injector.updatePercentText("72%", android.graphics.Color.WHITE)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        val appliedSpanned = trackedTv.text as android.text.Spanned
        kotlin.test.assertEquals("72%", appliedSpanned.toString())
        val tvSpans = appliedSpanned.getSpans(0, appliedSpanned.length, android.text.style.RelativeSizeSpan::class.java)
        kotlin.test.assertEquals(1, tvSpans.size)
        kotlin.test.assertEquals(0.8f, tvSpans[0].sizeChange)
        kotlin.test.assertEquals(2, appliedSpanned.getSpanStart(tvSpans[0]))
        kotlin.test.assertEquals(3, appliedSpanned.getSpanEnd(tvSpans[0]))
    }
}
