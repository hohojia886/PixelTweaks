package io.github.hohojia886.pixeltweaks.core.xposed

import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeatureHealthGuardTest {

    private data class CapturedLog(
        val level: String,
        val tag: String,
        val msg: String,
        val tr: Throwable?,
    )

    private val capturedLogs = mutableListOf<CapturedLog>()
    private lateinit var originalLogger: Logger.Logger
    private lateinit var module: XposedModule

    private class SampleTarget {
        fun compute(value: String): String = "orig:$value"
    }

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        capturedLogs.clear()
        originalLogger = Logger.logger
        Logger.logger = object : Logger.Logger {
            override fun v(tag: String, msg: String) { capturedLogs += CapturedLog("v", tag, msg, null) }
            override fun d(tag: String, msg: String) { capturedLogs += CapturedLog("d", tag, msg, null) }
            override fun i(tag: String, msg: String) { capturedLogs += CapturedLog("i", tag, msg, null) }
            override fun w(tag: String, msg: String) { capturedLogs += CapturedLog("w", tag, msg, null) }
            override fun e(tag: String, msg: String, tr: Throwable?) {
                capturedLogs += CapturedLog("e", tag, msg, tr)
            }
        }
        module = mock(XposedModule::class.java)
    }

    @After
    fun tearDown() {
        Logger.logger = originalLogger
        FeatureHealthGuard.resetForTest()
    }

    @Test
    fun testCircuitTripsAtThresholdAndEmitsSingleCircuitOpenLog() {
        val handle = FeatureHealthGuard.handleFor("SampleFeature", failureThreshold = 5)

        repeat(4) { attempt ->
            val openNow = handle.recordFailure(IllegalStateException("fault-$attempt"), "hook-$attempt")
            assertFalse(openNow)
            assertFalse(handle.isTripped)
        }
        assertEquals(0, capturedLogs.count { it.msg.startsWith("[CircuitOpen]") })

        assertTrue(handle.recordFailure(IllegalStateException("fault-4"), "hook-4"))
        assertTrue(handle.isTripped)
        assertTrue(FeatureHealthGuard.isTripped("SampleFeature"))

        // Further failures must not spam additional [CircuitOpen] logs.
        repeat(3) { extra ->
            assertTrue(handle.recordFailure(IllegalStateException("extra-$extra"), "extra"))
        }

        val circuitOpenLogs = capturedLogs.filter { it.msg.startsWith("[CircuitOpen]") }
        assertEquals(1, circuitOpenLogs.size)
        assertEquals("PXTK_Hook", circuitOpenLogs[0].tag)

        val snap = FeatureHealthGuard.snapshot("SampleFeature")!!
        assertEquals("SampleFeature", snap.featureName)
        assertEquals(8, snap.consecutiveFailures)
        assertEquals(8L, snap.totalFailures)
        assertTrue(snap.circuitOpen)
    }

    @Test
    fun testRecordSuccessResetsConsecutiveFailures() {
        val handle = FeatureHealthGuard.handleFor("RecoveringFeature", failureThreshold = 3)

        handle.recordFailure(RuntimeException("f1"))
        handle.recordFailure(RuntimeException("f2"))
        assertFalse(handle.isTripped)
        assertEquals(2, handle.snapshot().consecutiveFailures)

        handle.recordSuccess()
        assertEquals(0, handle.snapshot().consecutiveFailures)
        assertEquals(2L, handle.snapshot().totalFailures)
        assertFalse(handle.isTripped)

        handle.recordFailure(RuntimeException("f3"))
        handle.recordFailure(RuntimeException("f4"))
        assertFalse(handle.isTripped)
        handle.recordFailure(RuntimeException("f5"))
        assertTrue(handle.isTripped)
    }

    @Test
    fun testTripImmediatelyAndSnapshotsSortingAndReset() {
        val b = FeatureHealthGuard.handleFor("Beta")
        val a = FeatureHealthGuard.handleFor("Alpha")

        b.tripImmediately(IllegalStateException("init failure"), "android")
        b.tripImmediately(IllegalStateException("duplicate"), "android")

        assertTrue(b.isTripped)
        assertFalse(a.isTripped)
        assertEquals(listOf("Alpha", "Beta"), FeatureHealthGuard.snapshots().map { it.featureName })
        assertEquals(1, capturedLogs.count { it.msg.startsWith("[CircuitOpen]") })

        FeatureHealthGuard.resetForTest()
        assertFalse(FeatureHealthGuard.isTripped("Beta"))
        assertNull(FeatureHealthGuard.snapshot("Beta"))
        assertTrue(FeatureHealthGuard.snapshots().isEmpty())
    }

    @Test
    fun testLastErrorCaptureSanitizationTruncationAndReset() {
        val handle = FeatureHealthGuard.handleFor("ErrorDetailFeature", failureThreshold = 3)
        assertNull(handle.snapshot().lastError)

        handle.recordFailure(IllegalStateException("line1\nline2\r\nline3"), "phase\nA")
        assertEquals("IllegalStateException: line1 line2 line3 (phase A)", handle.snapshot().lastError)

        // recordSuccess resets consecutive count but keeps lastError for diagnostics.
        handle.recordSuccess()
        assertEquals(0, handle.snapshot().consecutiveFailures)
        assertEquals("IllegalStateException: line1 line2 line3 (phase A)", handle.snapshot().lastError)

        val longMsg = "x".repeat(300)
        handle.tripImmediately(RuntimeException(longMsg), "init")
        val truncated = handle.snapshot().lastError!!
        assertEquals(FeatureHealthGuard.MAX_ERROR_SUMMARY_LENGTH, truncated.length)
        assertTrue(truncated.endsWith("..."))
        assertTrue(truncated.startsWith("RuntimeException: "))

        handle.reset()
        assertNull(handle.snapshot().lastError)
    }

    @Test
    fun testHookBeforeGuardedIsolatesModuleFaultsAndPreservesProceedExceptions() {
        val health = FeatureHealthGuard.handleFor("BeforeFeature")
        val hooker = captureHooker()
        val method = SampleTarget::class.java.getDeclaredMethod("compute", String::class.java)
        var invocations = 0

        module.hookBeforeGuarded(method, health) {
            invocations++
            error("module before failure")
        }

        val proceedFailChain = fakeChain(proceedBlock = { throw IllegalArgumentException("os exception") })
        assertFailsWith<IllegalArgumentException> {
            hooker().intercept(proceedFailChain)
        }

        val okChain = fakeChain(proceedBlock = { "orig-ok" })
        repeat(5) {
            assertEquals("orig-ok", hooker().intercept(okChain))
        }
        assertTrue(health.isTripped)
        assertEquals(5, invocations)

        // Once tripped, module callback stops running completely while chain.proceed still runs.
        assertEquals("orig-ok", hooker().intercept(okChain))
        assertEquals(5, invocations)
    }

    @Test
    fun testHookAfterGuardedIsolatesModuleFaultsAndPropagatesProceedExceptions() {
        var callbackCount = 0
        val health = FeatureHealthGuard.handleFor("AfterFeature")
        val hooker = captureHooker()
        val method = SampleTarget::class.java.getDeclaredMethod("compute", String::class.java)

        module.hookAfterGuarded(method, health) { _, _ ->
            callbackCount++
            error("module after failure")
        }

        val throwingProceedChain = fakeChain(proceedBlock = { throw SecurityException("os security exception") })
        assertFailsWith<SecurityException> {
            hooker().intercept(throwingProceedChain)
        }
        assertEquals(0, callbackCount)
        assertEquals(0L, health.snapshot().totalFailures)

        val okChain = fakeChain(proceedBlock = { "result-value" })
        repeat(6) {
            assertEquals("result-value", hooker().intercept(okChain))
        }
        assertTrue(health.isTripped)
        assertEquals(5, callbackCount)
    }

    @Test
    fun testHookInterceptGuardedSupportsProceedOverrideAndProceedExceptions() {
        val health = FeatureHealthGuard.handleFor("InterceptFeature")
        val hooker = captureHooker()
        val method = SampleTarget::class.java.getDeclaredMethod("compute", String::class.java)

        var mode = "override"
        var blockRuns = 0
        module.hookInterceptGuarded(method, health) {
            blockRuns++
            when (mode) {
                "override" -> "spoofed"
                "proceed" -> HookProceed
                else -> error("module intercept boom")
            }
        }

        var proceedCalls = 0
        val okChain = fakeChain(proceedBlock = {
            proceedCalls++
            "native"
        })

        assertEquals("spoofed", hooker().intercept(okChain))
        assertEquals(0, proceedCalls)

        mode = "proceed"
        assertEquals("native", hooker().intercept(okChain))
        assertEquals(1, proceedCalls)

        // Framework exception from chain.proceed() must propagate without triggering module failures.
        val throwingProceedChain = fakeChain(proceedBlock = { throw IllegalStateException("framework boom") })
        assertFailsWith<IllegalStateException> {
            hooker().intercept(throwingProceedChain)
        }
        assertEquals(0L, health.snapshot().totalFailures)

        mode = "throw"
        repeat(6) {
            assertEquals("native", hooker().intercept(okChain))
        }
        assertTrue(health.isTripped)
        assertEquals(8, blockRuns) // 3 non-throwing calls + 5 failing calls prior to circuit trip
    }

    @Test
    fun testVirtualMachineErrorRethrownUnwrapped() {
        val health = FeatureHealthGuard.handleFor("VmErrorFeature")
        val hooker = captureHooker()
        val method = SampleTarget::class.java.getDeclaredMethod("compute", String::class.java)

        module.hookBeforeGuarded(method, health) {
            throw object : VirtualMachineError("simulated vm error") {}
        }

        assertFailsWith<VirtualMachineError> {
            hooker().intercept(fakeChain { "ok" })
        }
    }

    @Test
    fun testHookModifyArgsGuardedSupportsUnmodifiableArgsAndDoesNotTripCircuit() {
        val health = FeatureHealthGuard.handleFor("ModifyArgsFeature")
        val hooker = captureHooker()
        val method = SampleTarget::class.java.getDeclaredMethod("compute", String::class.java)

        module.hookModifyArgsGuarded(method, health) { chain ->
            if (chain.args.getOrNull(0) == "vpn") {
                chain.args.toTypedArray().apply {
                    this[1] = false
                }
            } else {
                null
            }
        }

        val unmodifiableArgs = java.util.Collections.unmodifiableList(listOf<Any?>("vpn", true))
        val overrideChain = mock(XposedInterface.Chain::class.java)
        whenever(overrideChain.args).thenReturn(unmodifiableArgs)
        whenever(overrideChain.proceed(any<Array<Any?>>())).thenAnswer { inv ->
            val args = inv.getArgument<Array<Any?>>(0)
            "modified:${args[0]}=${args[1]}"
        }

        repeat(6) {
            assertEquals("modified:vpn=false", hooker().intercept(overrideChain))
        }
        assertFalse(health.isTripped)
        assertEquals(0L, health.snapshot().totalFailures)

        val passthroughChain = mock(XposedInterface.Chain::class.java)
        whenever(passthroughChain.args).thenReturn(java.util.Collections.unmodifiableList(listOf<Any?>("wifi", true)))
        whenever(passthroughChain.proceed()).thenReturn("original-proceed")
        assertEquals("original-proceed", hooker().intercept(passthroughChain))
        assertFalse(health.isTripped)
    }

    private fun captureHooker(): () -> XposedInterface.Hooker {
        var captured: XposedInterface.Hooker? = null
        val builder = mock(XposedInterface.HookBuilder::class.java)
        val handle = mock(XposedInterface.HookHandle::class.java)
        whenever(module.hook(any())).thenReturn(builder)
        whenever(builder.intercept(any())).thenAnswer { inv ->
            captured = inv.getArgument(0)
            handle
        }
        return { captured!! }
    }

    private fun fakeChain(proceedBlock: () -> Any?): XposedInterface.Chain {
        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.args).thenReturn(mutableListOf())
        whenever(chain.proceed()).thenAnswer { proceedBlock() }
        return chain
    }
}
