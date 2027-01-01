package io.github.hohojia886.pixeltweaks.features.battery

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnergyRingHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        EnergyRingHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testSettingsSyncUpdatesRingConfig() {
        EnergyRingHook.onHook(HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, true)
                putExtra(PreferenceKeys.RING_ONLY_CHARGING, true)
                putExtra(PreferenceKeys.ENABLE_RING_ROTATION, true)
                putExtra(PreferenceKeys.RING_RADIUS_OFFSET, 1.5f)
                putExtra(PreferenceKeys.RING_STROKE_WIDTH, 2.5f)
            }
        )

        assertTrue(EnergyRingHook.isEnabled)
        assertTrue(EnergyRingHook.ringOnlyCharging)
        assertTrue(EnergyRingHook.ringRotation)
        assertEquals(1.5f, EnergyRingHook.ringRadiusOffset)
        assertEquals(2.5f, EnergyRingHook.ringStrokeWidth)
    }

    @Test
    fun testSettingChangedUpdatesEnabledFlag() {
        EnergyRingHook.onHook(HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )

        assertTrue(EnergyRingHook.isEnabled)
    }

    @Test
    fun testEnergyRingViewUsesHardwareLayerAndHidesInLandscape() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val portraitConfig = android.content.res.Configuration(ctx.resources.configuration).apply {
            orientation = android.content.res.Configuration.ORIENTATION_PORTRAIT
        }
        val landscapeConfig = android.content.res.Configuration(ctx.resources.configuration).apply {
            orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }

        val view = EnergyRingView(ctx)
        assertEquals(android.view.View.LAYER_TYPE_NONE, view.layerType)

        view.dispatchConfigurationChanged(portraitConfig)
        view.updateConfig(
            enabled = true,
            screenOn = true,
            level = 75,
            charging = false,
            powerSave = false,
            onlyCharge = false,
            rotation = false,
            offsetDp = 0f,
            strokeDp = 2.0f,
        )
        assertTrue(view.shouldBeVisibleNow())
        assertEquals(android.view.View.VISIBLE, view.visibility)

        view.dispatchConfigurationChanged(landscapeConfig)
        kotlin.test.assertFalse(view.shouldBeVisibleNow())
        assertEquals(android.view.View.GONE, view.visibility)
    }

    @Test
    fun testOverlaySkipsMountWhenDisabledRetriesAfterAddViewFailureAndDetachesOnDisable() {
        val baseCtx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val mockWm = mock(android.view.WindowManager::class.java)
        var failAddView = true
        org.mockito.kotlin.doAnswer {
            if (failAddView) throw android.view.WindowManager.BadTokenException("not ready")
            null
        }.whenever(mockWm).addView(org.mockito.kotlin.any(), org.mockito.kotlin.any())

        val wrapperCtx = object : android.content.ContextWrapper(baseCtx) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getSystemService(name: String): Any? =
                if (name == android.content.Context.WINDOW_SERVICE) mockWm else super.getSystemService(name)
        }

        // Disabled on context ready: overlay must NOT attach.
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, false)
        EnergyRingHook.onHook(HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false))
        ProcessRuntime.notifyContextAvailable(wrapperCtx)
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        kotlin.test.assertFalse(EnergyRingHook.hasAttachedOverlayForTest)

        // Enabling while WindowManager.addView fails must leave overlayView null for future retry.
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        kotlin.test.assertFalse(EnergyRingHook.hasAttachedOverlayForTest)

        // Once WindowManager accepts addView, toggling attaches cleanly.
        failAddView = false
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            }
        )
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        assertTrue(EnergyRingHook.hasAttachedOverlayForTest)

        // Toggling off detaches overlay cleanly.
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CAMERA_ENERGY_RING)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            }
        )
        org.robolectric.shadows.ShadowLooper.runUiThreadTasks()
        kotlin.test.assertFalse(EnergyRingHook.hasAttachedOverlayForTest)
        org.mockito.Mockito.verify(mockWm).removeViewImmediate(org.mockito.kotlin.any())
    }
}
