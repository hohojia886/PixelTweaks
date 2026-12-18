package io.github.hohojia886.pixeltweaks.core.system

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemUiEventHubTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        SystemUiEventHub.resetForTest()
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        SystemUiEventHub.resetForTest()
    }

    @Test
    fun testScreenBroadcastsUpdateStateAndDeduplicateListeners() {
        val observed = mutableListOf<Boolean>()
        val listener: (Boolean) -> Unit = { observed.add(it) }
        SystemUiEventHub.addScreenListener(listener)
        // Duplicate listener registration should be ignored.
        SystemUiEventHub.addScreenListener(listener)

        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_SCREEN_OFF), context)
        assertFalse(SystemUiEventHub.isScreenOn)
        assertEquals(listOf(false), observed)

        // Redundant SCREEN_OFF must not re-fire.
        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_SCREEN_OFF), context)
        assertEquals(listOf(false), observed)

        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_SCREEN_ON), context)
        assertTrue(SystemUiEventHub.isScreenOn)
        assertEquals(listOf(false, true), observed)
    }

    @Test
    fun testBatteryAndPowerBroadcastsNormalizeAndDeduplicateState() {
        val states = mutableListOf<SystemBatteryState>()
        SystemUiEventHub.addBatteryListener { states.add(it) }

        val chargingIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 42)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_USB)
        }
        SystemUiEventHub.handleIntent(chargingIntent, context)
        assertEquals(42, SystemUiEventHub.batteryState.level)
        assertTrue(SystemUiEventHub.batteryState.isCharging)
        assertEquals(1, states.size)

        // Identical battery broadcast must be ignored.
        SystemUiEventHub.handleIntent(chargingIntent, context)
        assertEquals(1, states.size)

        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_POWER_DISCONNECTED), context)
        assertFalse(SystemUiEventHub.batteryState.isCharging)
        assertEquals(2, states.size)

        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_POWER_CONNECTED), context)
        assertTrue(SystemUiEventHub.batteryState.isCharging)
        assertEquals(3, states.size)
    }

    @Test
    fun testUserPresentAndPowerSaveListenersReceiveEventsAndIsolateExceptions() {
        var userPresentCount = 0
        var powerSaveState: Boolean? = null

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        shadowOf(pm).setIsPowerSaveMode(true)

        SystemUiEventHub.addUserPresentListener { error("simulated failure") }
        SystemUiEventHub.addUserPresentListener { userPresentCount++ }
        SystemUiEventHub.addPowerSaveListener { powerSaveState = it }

        SystemUiEventHub.handleIntent(Intent(Intent.ACTION_USER_PRESENT), context)
        SystemUiEventHub.handleIntent(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), context)

        assertEquals(1, userPresentCount)
        assertTrue(SystemUiEventHub.isPowerSaveMode)
        assertEquals(true, powerSaveState)
    }

    @Test
    fun testEnsureRegisteredUsesReceiverExportedAndProbesBatteryManagerFallback() {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val shadowBm = shadowOf(bm)
        shadowBm.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 73)
        shadowBm.setIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        shadowBm.setIsCharging(true)

        SystemUiEventHub.ensureRegistered(context)

        assertEquals(73, SystemUiEventHub.batteryState.level)
        assertTrue(SystemUiEventHub.batteryState.isCharging)

        val receivers = shadowOf(context as android.app.Application).registeredReceivers
        val hubWrapper = receivers.firstOrNull {
            it.intentFilter.hasAction(Intent.ACTION_BATTERY_CHANGED)
        }
        assertTrue(hubWrapper != null)
        assertTrue((hubWrapper.flags and Context.RECEIVER_EXPORTED) != 0)
    }
}
