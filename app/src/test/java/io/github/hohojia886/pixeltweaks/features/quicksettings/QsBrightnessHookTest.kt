package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedModule
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QsBrightnessHookTest {

    private interface FakeModifier {
        fun then(other: FakeModifier): FakeModifier
        fun foldIn(initial: Any?, operation: kotlin.jvm.functions.Function2<Any?, Any?, Any?>): Any?
    }

    private class SimpleModifier(private val tag: String) : FakeModifier {
        override fun then(other: FakeModifier): FakeModifier = ChainedModifier(this, other)
        override fun foldIn(initial: Any?, operation: kotlin.jvm.functions.Function2<Any?, Any?, Any?>): Any? =
            operation.invoke(initial, this)
        override fun toString(): String = tag
    }

    private class ChainedModifier(
        private val first: FakeModifier,
        private val second: FakeModifier,
    ) : FakeModifier {
        override fun then(other: FakeModifier): FakeModifier = ChainedModifier(this, other)
        override fun foldIn(initial: Any?, operation: kotlin.jvm.functions.Function2<Any?, Any?, Any?>): Any? {
            val acc = first.foldIn(initial, operation)
            return second.foldIn(acc, operation)
        }
    }

    @Suppress("unused")
    private class FakePaddingHelper {
        companion object {
            @JvmStatic
            fun padding(
                modifier: FakeModifier,
                start: Float,
                top: Float,
                end: Float,
                bottom: Float,
            ): FakeModifier = SimpleModifier("padding($start,$top,$end,$bottom)")
        }
    }

    private class FakeDrawInContainerElement : FakeModifier {
        override fun then(other: FakeModifier): FakeModifier = ChainedModifier(this, other)
        override fun foldIn(initial: Any?, operation: kotlin.jvm.functions.Function2<Any?, Any?, Any?>): Any? =
            operation.invoke(initial, this)
    }

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences
    private lateinit var context: Context

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        QsBrightnessHook.resetForTest()

        context = ApplicationProvider.getApplicationContext()
        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
    }

    @After
    fun tearDown() {
        FeatureHealthGuard.resetForTest()
        QsBrightnessHook.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
    }

    @Test
    fun testDefaultsAreFalseAndReactiveBroadcastTriggersRecomposition() {
        QsBrightnessHook.onHook(
            HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        )
        assertFalse(QsBrightnessHook.isQqsBrightnessEnabled)
        assertFalse(QsBrightnessHook.isAutoBrightnessEnabled)
        assertTrue(QsBrightnessHook.composeBridge.isAvailable())

        val v0 = QsBrightnessHook.composeBridge.currentVersion

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertTrue(QsBrightnessHook.isQqsBrightnessEnabled)
        assertTrue(QsBrightnessHook.composeBridge.currentVersion > v0)

        val v1 = QsBrightnessHook.composeBridge.currentVersion
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertTrue(QsBrightnessHook.isAutoBrightnessEnabled)
        assertTrue(QsBrightnessHook.composeBridge.currentVersion > v1)
    }

    @Test
    fun testOnHookIsSingleShotAgainstDuplicateDispatches() {
        val classLoader = mock(ClassLoader::class.java)
        val ctx = HookContext(module, classLoader, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)

        QsBrightnessHook.onHook(ctx)
        clearInvocations(classLoader)

        QsBrightnessHook.onHook(ctx)
        verifyNoInteractions(classLoader)
    }

    @Test
    fun testQqsLayoutPrependsBrightnessAboveTilesAndPreventsDoubleWrap() {
        val order = mutableListOf<String>()
        val originalTiles = object : Function2<Any?, Any?, Unit> {
            override fun invoke(p1: Any?, p2: Any?) {
                order.add("tiles")
            }
        }
        QsBrightnessHook.setComposeHandlesForTest(
            fn2 = Function2::class.java,
            unit = Unit,
        )

        // Disabled -> should not inject.
        assertFalse(QsBrightnessHook.shouldInjectQqsLayout(listOf(originalTiles, false)))

        QsBrightnessHook.isQqsBrightnessEnabled = true
        // Split-shade mediaInRow == true or explicit splitShade -> must skip.
        assertFalse(QsBrightnessHook.shouldInjectQqsLayout(listOf(originalTiles, true)))
        assertFalse(QsBrightnessHook.shouldInjectQqsLayout(listOf(originalTiles, false), splitShade = true))
        assertTrue(QsBrightnessHook.shouldInjectQqsLayout(listOf(originalTiles, false)))

        val cache = mutableMapOf<Any, WeakReference<Any>>()
        val wrapped = QsBrightnessHook.getOrCreatePrependedSlot(cache, originalTiles, "TestQqs") {
            order.add("brightness")
        }
        assertNotNull(wrapped)
        assertSame(
            wrapped,
            QsBrightnessHook.getOrCreatePrependedSlot(cache, originalTiles, "TestQqs") {
                order.add("brightness")
            },
        )
        assertFalse(QsBrightnessHook.shouldInjectQqsLayout(listOf(wrapped, false)))

        // Toggling auto-brightness while QQS stays enabled must preserve wrappedSlotInstances tracking.
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_QQS_BRIGHTNESS_SLIDER, true)
        ModuleSettings.putForTest(PreferenceKeys.ENABLE_QS_AUTO_BRIGHTNESS, true)
        QsBrightnessHook.handleSettingsUpdate(ModuleSettings)
        assertTrue(QsBrightnessHook.isWrappedSlot(wrapped))
        assertFalse(QsBrightnessHook.shouldInjectQqsLayout(listOf(wrapped, false)))

        val invokeMethod = wrapped.javaClass.methods.first { it.name == "invoke" && it.parameterCount == 2 }
        invokeMethod.invoke(wrapped, Any(), 0)
        assertEquals(listOf("brightness", "tiles"), order)

        // When disabled before next pass, cached proxy must omit brightness cleanly.
        order.clear()
        QsBrightnessHook.isQqsBrightnessEnabled = false
        invokeMethod.invoke(wrapped, Any(), 0)
        assertEquals(listOf("tiles"), order)
    }

    @Test
    fun testSliderModifierPaddingUnwrapsAndRestartBitIsDetected() {
        val paddingMethod = FakePaddingHelper::class.java.getMethod(
            "padding",
            FakeModifier::class.java,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        )
        val thenMethod = FakeModifier::class.java.getMethod("then", FakeModifier::class.java)
        val foldInMethod = FakeModifier::class.java.getMethod(
            "foldIn",
            Any::class.java,
            Function2::class.java,
        )

        QsBrightnessHook.setComposeHandlesForTest(
            fn2 = Function2::class.java,
            modifierCompanion = SimpleModifier("companion"),
            padding = paddingMethod,
            then = thenMethod,
            foldIn = foldInMethod,
        )

        val original = SimpleModifier("orig")
        val padded = QsBrightnessHook.resolveSliderModifier(original, shouldPad = true)
        assertNotSame(original, padded)
        // Re-evaluating with the already padded modifier must stay idempotent.
        assertSame(padded, QsBrightnessHook.resolveSliderModifier(padded, shouldPad = true))
        // Disabling restores the unwrapped original modifier.
        assertSame(original, QsBrightnessHook.resolveSliderModifier(padded, shouldPad = false))

        // Restart flag detection (changed & 1).
        assertFalse(QsBrightnessHook.isSliderRestart(listOf(Any(), 0b00), composerIndex = 0))
        assertTrue(QsBrightnessHook.isSliderRestart(listOf(Any(), 0b01), composerIndex = 0))
        assertTrue(QsBrightnessHook.isSliderRestart(listOf(Any(), 0b11), composerIndex = 0))
    }

    @Test
    fun testMirrorModifierDetectionRecognizesComposeOverlayElements() {
        val foldInMethod = FakeModifier::class.java.getMethod(
            "foldIn",
            Any::class.java,
            Function2::class.java,
        )
        QsBrightnessHook.setComposeHandlesForTest(
            fn2 = Function2::class.java,
            foldIn = foldInMethod,
        )

        val normal = SimpleModifier("normal")
        assertFalse(QsBrightnessHook.isSliderMirroringModifier(normal))

        // Synthetic element outside com.android.compose.ui.graphics is not a mirror.
        val localFake = FakeDrawInContainerElement()
        assertFalse(QsBrightnessHook.isSliderMirroringModifier(localFake))

        assertTrue(QsBrightnessHook.isMirrorElementClassName("com.android.compose.ui.graphics.DrawInContainerElement"))
        assertTrue(QsBrightnessHook.isMirrorElementClassName("com.android.compose.ui.graphics.DrawInOverlayModifier"))
        assertTrue(QsBrightnessHook.isMirrorElementClassName("com.android.compose.ui.graphics.ContainerElement"))
        assertFalse(QsBrightnessHook.isMirrorElementClassName("com.android.compose.ui.graphics.NormalElement"))
        assertFalse(QsBrightnessHook.isMirrorElementClassName("com.example.DrawInContainerElement"))
    }

    @Test
    fun testThreeSubsystemCircuitsAreIsolated() {
        val fragmentHealth = FeatureHealthGuard.handleFor(QsBrightnessHook.CIRCUIT_QS_FRAGMENT)
        repeat(FeatureHealthGuard.DEFAULT_FAILURE_THRESHOLD) { i ->
            fragmentHealth.recordFailure(IllegalStateException("fragment fault $i"))
        }

        assertTrue(fragmentHealth.isTripped)
        assertFalse(FeatureHealthGuard.isTripped(QsBrightnessHook.CIRCUIT_SCENE_CONTAINER))
        assertFalse(FeatureHealthGuard.isTripped(QsBrightnessHook.CIRCUIT_AUTO_BRIGHTNESS))
    }

    @Test
    fun testAutoBrightnessToggleViewTogglesSettingSyncsAndDetachesCleanly() {
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )

        val toggle = AutoBrightnessToggleView(context)
        assertFalse(toggle.isAutoModeForTest)

        // Attach via Window-like shadow call sequence.
        val attachMethod = android.view.View::class.java.getDeclaredMethod("onAttachedToWindow").apply {
            isAccessible = true
        }
        val detachMethod = android.view.View::class.java.getDeclaredMethod("onDetachedFromWindow").apply {
            isAccessible = true
        }
        attachMethod.invoke(toggle)

        toggle.performClick()
        assertTrue(toggle.isAutoModeForTest)
        assertEquals(
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE),
        )

        // External write reflected via sync(animate = false).
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        toggle.sync(animate = false)
        assertFalse(toggle.isAutoModeForTest)

        detachMethod.invoke(toggle)
        // Second detach must remain a safe no-op.
        detachMethod.invoke(toggle)
    }

    @Test
    fun testSharedQsBrightnessSlotBypassesElementWhenDisabled() {
        var brightnessInvoked = 0
        val brightness = object : Function2<Any?, Any?, Unit> {
            override fun invoke(p1: Any?, p2: Any?) {
                brightnessInvoked++
            }
        }
        val fakeScope = object {
            @Suppress("unused")
            fun Element(a: Any?, b: Any?, c: Any?, d: Any?, e: Any?) {
                throw AssertionError("Element must not be invoked when QQS brightness is disabled")
            }
        }
        QsBrightnessHook.setComposeHandlesForTest(
            fn2 = Function2::class.java,
            unit = Unit,
            qsScope = fakeScope,
            sharedKey = Any(),
        )
        QsBrightnessHook.isQqsBrightnessEnabled = false

        val shared = QsBrightnessHook.getOrCreateSharedQsBrightnessSlot(brightness)
        assertNotNull(shared)
        val invokeMethod = shared.javaClass.methods.first { it.name == "invoke" && it.parameterCount == 2 }
        invokeMethod.invoke(shared, Any(), 0)
        assertEquals(1, brightnessInvoked)
    }

    @Test
    fun testAutoBrightnessAnimatorClearsOnEndAndSkipsRedundantSync() {
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        val toggle = AutoBrightnessToggleView(context)
        toggle.performClick()

        val firstAnimator = toggle.activeAnimatorForTest
        assertNotNull(firstAnimator)

        // Repeating sync(animate = true) for the same state must not replace/restart the animator.
        toggle.sync(animate = true)
        assertSame(firstAnimator, toggle.activeAnimatorForTest)

        // Once ended, animator must clear to null and redundant sync(animate = true) must stay idle.
        firstAnimator.end()
        assertEquals(null, toggle.activeAnimatorForTest)
        toggle.sync(animate = true)
        assertEquals(null, toggle.activeAnimatorForTest)
    }
}
