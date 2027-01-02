package io.github.hohojia886.pixeltweaks.features.quicksettings

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.service.notification.StatusBarNotification
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OngoingNotificationPinHookTest {

    private lateinit var module: XposedModule
    private lateinit var prefs: SharedPreferences
    private lateinit var hookBuilder: XposedInterface.HookBuilder
    private lateinit var hookHandle: XposedInterface.HookHandle

    @Before
    fun setUp() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        OngoingNotificationPinHook.resetForTest()

        module = mock(XposedModule::class.java)
        prefs = mock(SharedPreferences::class.java)
        hookBuilder = mock(XposedInterface.HookBuilder::class.java)
        hookHandle = mock(XposedInterface.HookHandle::class.java)

        val appInfo = ApplicationInfo().apply { uid = 1000 }
        whenever(module.moduleApplicationInfo).thenReturn(appInfo)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(prefs)
        whenever(module.hook(any())).thenReturn(hookBuilder)
        whenever(hookBuilder.intercept(any())).thenReturn(hookHandle)
    }

    @After
    fun tearDown() {
        FeatureHealthGuard.resetForTest()
        ModuleSettings.resetForTest()
        ProcessRuntime.resetForTest()
        OngoingNotificationPinHook.resetForTest()
    }

    @Test
    fun testDefaultDisabledAndReactiveBroadcastToggle() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        assertFalse(OngoingNotificationPinHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            },
        )
        assertTrue(OngoingNotificationPinHook.isEnabled)

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_PIN_ONGOING_NOTIFICATIONS)
                putExtra(PreferenceKeys.EXTRA_VALUE, false)
            },
        )
        assertFalse(OngoingNotificationPinHook.isEnabled)
    }

    @Test
    fun testSingleShotGuardPreventsDuplicateHooks() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        OngoingNotificationPinHook.onHook(ctx)
        verify(module, times(1)).hook(any())
    }

    @Test
    fun testEvaluateNonDismissableFallbackRules() {
        val ongoingSbn = mockSbn(isOngoing = true)
        val regularSbn = mockSbn(isOngoing = false)

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable(ongoingSbn, false))
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, true))

        OngoingNotificationPinHook.isEnabled = true
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(ongoingSbn, false))
        assertEquals(true, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable(regularSbn, false))
        assertEquals(false, OngoingNotificationPinHook.evaluateNonDismissable("not-sbn", false))
    }

    @Test
    fun testCircuitBreakerTripBypassesTransform() {
        val ctx = HookContext(module, javaClass.classLoader!!, IpcContract.SYSTEMUI_PACKAGE, isSystemServer = false)
        OngoingNotificationPinHook.onHook(ctx)
        OngoingNotificationPinHook.isEnabled = true

        val captor = ArgumentCaptor.forClass(XposedInterface.Hooker::class.java)
        verify(hookBuilder).intercept(captor.capture())

        val ongoingSbn = mockSbn(isOngoing = true)
        val chain = mock(XposedInterface.Chain::class.java)
        whenever(chain.thisObject).thenReturn(ongoingSbn)
        whenever(chain.proceed()).thenReturn(false)

        assertEquals(true, captor.value.intercept(chain))

        FeatureHealthGuard.handleFor(OngoingNotificationPinHook.name)
            .tripImmediately(IllegalStateException("simulated failure"))
        assertEquals(false, captor.value.intercept(chain))
    }

    @Suppress("unused")
    private class FakeNotificationEntry(
        private val sbn: StatusBarNotification,
        private val attachedChildren: List<Any?>? = null,
    ) {
        fun getSbn(): StatusBarNotification = sbn
        fun getAttachedNotifChildren(): List<Any?>? = attachedChildren
    }

    @Suppress("unused")
    private class FakeGroupEntry(
        private val summary: Any? = null,
        private val children: List<Any?> = emptyList(),
    ) {
        fun getSummary(): Any? = summary
        fun getChildren(): List<Any?> = children
    }

    @Suppress("unused")
    private class FakeBundleEntry(
        private val children: List<Any?> = emptyList(),
    ) {
        fun getChildren(): List<Any?> = children
    }

    @Suppress("unused")
    private class FakeNotificationEntryAdapter(
        private val sbn: StatusBarNotification?,
        private val entry: Any? = null,
    ) {
        fun getSbn(): StatusBarNotification? = sbn
        fun getEntry(): Any? = entry
    }

    @Suppress("unused")
    private class FakeRowA16(
        private val adapter: Any?,
        var attachedChildren: List<Any?>? = null,
    ) {
        fun getEntryAdapter(): Any? = adapter
    }

    @Suppress("unused")
    private class FakeRowA15(
        private val entry: Any?,
        var attachedChildren: List<Any?>? = null,
    ) {
        fun getEntry(): Any? = entry
    }

    @Suppress("unused")
    private class FakeNotifCollectionWithGetter(
        private val entries: Map<String, Any>,
    ) {
        fun getEntry(key: String): Any? = entries[key]
    }

    @Suppress("unused")
    private class FakeNotifCollectionWithField(
        @JvmField val mNotificationSet: Map<String, Any>,
    )

    @Test
    fun testEvaluateRowDismissableInstantToggleForAndroid16EntryAdapterAndAndroid15Entry() {
        val ongoingSbn = mockSbn(isOngoing = true)
        val regularSbn = mockSbn(isOngoing = false)

        val a16OngoingRow = FakeRowA16(FakeNotificationEntryAdapter(ongoingSbn))
        val a16RegularRow = FakeRowA16(FakeNotificationEntryAdapter(regularSbn))
        val a15OngoingRow = FakeRowA15(FakeNotificationEntry(ongoingSbn))
        val a15RegularRow = FakeRowA15(FakeNotificationEntry(regularSbn))

        OngoingNotificationPinHook.isEnabled = true
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a16OngoingRow, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(a16RegularRow, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a15OngoingRow, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(a15RegularRow, true))
        // Native non-dismissable (lockscreen / FLAG_NO_DISMISS / guts) must stay false.
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a16RegularRow, false))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a15RegularRow, false))

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(a16OngoingRow, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(a15OngoingRow, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a16OngoingRow, false))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(a15OngoingRow, false))
    }

    @Test
    fun testEvaluateRowDismissableHandlesGroupsBundlesAndNormalSiblings() {
        val ongoingSbn = mockSbn(isOngoing = true)
        val regularSbn = mockSbn(isOngoing = false)

        val ongoingChildRow = FakeRowA16(FakeNotificationEntryAdapter(ongoingSbn))
        val normalSiblingRow = FakeRowA16(FakeNotificationEntryAdapter(regularSbn))
        val groupSummaryRow = FakeRowA16(
            adapter = FakeNotificationEntryAdapter(regularSbn),
            attachedChildren = listOf(normalSiblingRow, ongoingChildRow),
        )

        val summaryWithNotifChildren = FakeRowA15(
            FakeNotificationEntry(regularSbn, attachedChildren = listOf(FakeNotificationEntry(ongoingSbn))),
        )

        val bundleEntry = FakeBundleEntry(
            children = listOf(
                FakeGroupEntry(
                    summary = FakeNotificationEntry(regularSbn),
                    children = listOf(FakeNotificationEntry(ongoingSbn)),
                ),
            ),
        )
        val bundleRow = FakeRowA16(FakeNotificationEntryAdapter(sbn = null, entry = bundleEntry))

        val selfCycleRow = FakeRowA16(FakeNotificationEntryAdapter(regularSbn))
        selfCycleRow.attachedChildren = listOf(selfCycleRow)

        OngoingNotificationPinHook.isEnabled = true
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(groupSummaryRow, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(summaryWithNotifChildren, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateRowDismissable(bundleRow, true))
        // Normal sibling inside a group stays dismissable.
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(normalSiblingRow, true))
        // Cycle in attachedChildren terminates safely.
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(selfCycleRow, true))

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(groupSummaryRow, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(summaryWithNotifChildren, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateRowDismissable(bundleRow, true))
    }

    @Test
    fun testEvaluateProviderDismissableSupportsAndroid15EntryAndAndroid16KeyLookupAndIsolatedCircuit() {
        val ongoingEntry = FakeNotificationEntry(mockSbn(isOngoing = true))
        val regularEntry = FakeNotificationEntry(mockSbn(isOngoing = false))

        // Android 15 direct NotificationEntry argument path.
        OngoingNotificationPinHook.isEnabled = true
        assertEquals(false, OngoingNotificationPinHook.evaluateProviderDismissable(ongoingEntry, true))
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable(regularEntry, true))
        assertEquals(false, OngoingNotificationPinHook.evaluateProviderDismissable(regularEntry, false))

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable(ongoingEntry, true))

        // Android 16 String key lookup via NotifCollection#getEntry.
        val entryMap = mapOf("ongoing" to ongoingEntry, "regular" to regularEntry)
        OngoingNotificationPinHook.setNotifCollectionForTest(FakeNotifCollectionWithGetter(entryMap))
        OngoingNotificationPinHook.isEnabled = true
        assertEquals(false, OngoingNotificationPinHook.evaluateProviderDismissable("ongoing", true))
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable("regular", true))
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable("missing", true))

        OngoingNotificationPinHook.isEnabled = false
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable("ongoing", true))

        // Android 16 fallback via NotifCollection.mNotificationSet field.
        OngoingNotificationPinHook.setNotifCollectionForTest(FakeNotifCollectionWithField(entryMap))
        OngoingNotificationPinHook.isEnabled = true
        assertEquals(false, OngoingNotificationPinHook.evaluateProviderDismissable("ongoing", true))
        assertEquals(true, OngoingNotificationPinHook.evaluateProviderDismissable("regular", true))

        // Isolated provider circuit does not trip primary row circuit.
        val providerHealth = FeatureHealthGuard.handleFor(OngoingNotificationPinHook.CIRCUIT_PROVIDER)
        providerHealth.tripImmediately(IllegalStateException("provider failure"))
        assertTrue(providerHealth.isTripped)
        assertFalse(FeatureHealthGuard.isTripped(OngoingNotificationPinHook.name))
    }

    private fun mockSbn(isOngoing: Boolean): StatusBarNotification {
        val sbn = mock(StatusBarNotification::class.java)
        whenever(sbn.isOngoing).thenReturn(isOngoing)
        return sbn
    }
}
