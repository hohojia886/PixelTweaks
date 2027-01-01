@file:Suppress("DEPRECATION")

package io.github.hohojia886.pixeltweaks.features.launcher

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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClearAllButtonHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        ClearAllButtonHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @Test
    fun testInitialLoadAndReactiveUpdate() {
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_CLEAR_ALL, false)
        val classLoader = mock(ClassLoader::class.java)
        ClearAllButtonHook.onHook(HookContext(module, classLoader, "com.google.android.apps.nexuslauncher", isSystemServer = false))
        assertFalse(ClearAllButtonHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CLEAR_ALL)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertTrue(ClearAllButtonHook.isEnabled)
    }

    @Test
    fun testIsTabletModeThreshold() {
        val context = RuntimeEnvironment.getApplication()
        val config = context.resources.configuration
        config.smallestScreenWidthDp = 320
        context.resources.updateConfiguration(config, context.resources.displayMetrics)
        assertFalse(ClearAllButtonHook.isTabletMode(context))

        config.smallestScreenWidthDp = 600
        context.resources.updateConfiguration(config, context.resources.displayMetrics)
        assertTrue(ClearAllButtonHook.isTabletMode(context))
    }

    @Suppress("unused")
    private class FakeRecentsWithOverride(ctx: android.content.Context) : android.widget.FrameLayout(ctx) {
        override fun setVisibility(visibility: Int) {
            super.setVisibility(visibility)
        }
    }

    @Suppress("unused")
    private class FakeActionsNoOverride(ctx: android.content.Context) : android.widget.FrameLayout(ctx)

    @Test
    fun testResolveMethodBeforeViewStopsBeforeFrameworkBaseViews() {
        val override = ClearAllButtonHook.resolveMethodBeforeView(
            FakeRecentsWithOverride::class.java,
            "setVisibility",
            Int::class.javaPrimitiveType!!,
        )
        kotlin.test.assertNotNull(override)
        kotlin.test.assertEquals(FakeRecentsWithOverride::class.java, override.declaringClass)

        kotlin.test.assertNull(
            ClearAllButtonHook.resolveMethodBeforeView(FakeActionsNoOverride::class.java, "onFinishInflate")
        )
        kotlin.test.assertNull(
            ClearAllButtonHook.resolveMethodBeforeView(
                FakeActionsNoOverride::class.java,
                "setVisibility",
                Int::class.javaPrimitiveType!!,
            )
        )
    }
}
