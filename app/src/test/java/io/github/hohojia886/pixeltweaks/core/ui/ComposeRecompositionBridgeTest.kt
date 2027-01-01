package io.github.hohojia886.pixeltweaks.core.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.currentComposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposeRecompositionBridgeTest {

    @Test
    fun testBridgeInitializesAndTriggersRecomposition() {
        val bridge = ComposeRecompositionBridge("TestCompose")
        bridge.initialize(javaClass.classLoader!!)

        assertTrue(bridge.isAvailable())
        assertTrue(bridge.hasStateBridge())
        assertTrue(bridge.hasScopeBridge())

        var enabled = true
        var composeCount = 0
        var lastRenderedStockBattery = true

        val frameClock = BroadcastFrameClock()
        val job = Job()
        val coroutineContext = Dispatchers.Unconfined + frameClock + job
        val recomposer = Recomposer(coroutineContext)
        val recomposerJob = CoroutineScope(coroutineContext).launch {
            recomposer.runRecomposeAndApplyChanges()
        }

        val composition = Composition(noOpApplier(), recomposer)
        composition.setContent {
            composeCount++
            bridge.observe(listOf(currentComposer))
            lastRenderedStockBattery = !enabled
        }

        assertTrue(composeCount == 1)
        assertFalse(lastRenderedStockBattery)

        enabled = false
        bridge.trigger("enabled=false")
        frameClock.sendFrame(16_000_000L)
        assertTrue(composeCount == 2)
        assertTrue(lastRenderedStockBattery)

        enabled = true
        bridge.trigger("enabled=true")
        frameClock.sendFrame(32_000_000L)
        assertTrue(composeCount == 3)
        assertFalse(lastRenderedStockBattery)

        composition.dispose()
        recomposer.cancel()
        recomposerJob.cancel()
        job.cancel()
    }

    @Test
    fun testSnapshotStateAloneDrivesRecompositionWhenRecomposeScopeIsStripped() {
        val bridge = ComposeRecompositionBridge("TestCompose")
        bridge.initialize(javaClass.classLoader!!)
        bridge.clearScopeBridgeForTest()

        assertTrue(bridge.hasStateBridge())
        assertFalse(bridge.hasScopeBridge())

        var enabled = true
        var parentComposeCount = 0
        var stockBatteryRendered = false

        val frameClock = BroadcastFrameClock()
        val job = Job()
        val coroutineContext = Dispatchers.Unconfined + frameClock + job
        val recomposer = Recomposer(coroutineContext)
        val recomposerJob = CoroutineScope(coroutineContext).launch {
            recomposer.runRecomposeAndApplyChanges()
        }

        val composition = Composition(noOpApplier(), recomposer)
        composition.setContent {
            parentComposeCount++
            bridge.observe(listOf(currentComposer))
            stockBatteryRendered = !enabled
        }

        assertTrue(parentComposeCount == 1)
        assertFalse(stockBatteryRendered)

        enabled = false
        bridge.trigger("enabled=false")
        frameClock.sendFrame(16_000_000L)
        assertTrue(parentComposeCount == 2)
        assertTrue(stockBatteryRendered)

        enabled = true
        bridge.trigger("enabled=true")
        frameClock.sendFrame(32_000_000L)
        assertTrue(parentComposeCount == 3)
        assertFalse(stockBatteryRendered)

        composition.dispose()
        recomposer.cancel()
        recomposerJob.cancel()
        job.cancel()
    }

    @Test
    fun testReentrantObserveDuringInvalidateDoesNotThrowOrDeadlock() {
        val bridge = ComposeRecompositionBridge("TestCompose")
        var invalidateCalls = 0
        val scope = object {
            @Suppress("unused")
            fun invalidate() {
                invalidateCalls++
                // Re-entering bridge from inside invalidate() must not hit ConcurrentModificationException or deadlock.
                bridge.registerScopeForTest(Any(), this.javaClass.getMethod("invalidate"))
            }
        }
        bridge.registerScopeForTest(scope, scope.javaClass.getMethod("invalidate"))

        bridge.trigger("reentrant")
        assertTrue(invalidateCalls == 1)
    }

    private fun noOpApplier() = object : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) {}
        override fun insertBottomUp(index: Int, instance: Unit) {}
        override fun remove(index: Int, count: Int) {}
        override fun move(from: Int, to: Int, count: Int) {}
        override fun onClear() {}
    }
}
