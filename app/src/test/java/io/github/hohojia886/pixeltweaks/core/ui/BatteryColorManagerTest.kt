package io.github.hohojia886.pixeltweaks.core.ui

import android.graphics.Color
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatteryColorManagerTest {

    @Test
    fun testGetRingColorCriticalBatteryReturnsRed() {
        val color = BatteryColorManager.getRingColor(false, false, 8, 0f)
        assertEquals(BatteryColorManager.COLOR_RED, color)
    }

    @Test
    fun testGetRingColorPowerSaveModeReturnsOrangeYellow() {
        val color = BatteryColorManager.getRingColor(false, true, 50, 0f)
        assertEquals(BatteryColorManager.COLOR_ORANGE_YELLOW, color)
    }

    @Test
    fun testGetRingColorNormalReturnsGreen() {
        val color = BatteryColorManager.getRingColor(false, false, 80, 0f)
        assertEquals(BatteryColorManager.COLOR_GREEN, color)
    }

    @Test
    fun testGetRingColorChargingReturnsHsvColor() {
        val hue = 120f
        val expectedColor = Color.HSVToColor(floatArrayOf(hue, 0.85f, 1.0f))
        assertEquals(expectedColor, BatteryColorManager.getRingColor(true, false, 50, hue))
    }

    @Test
    fun testGetPercentTextColorNormalReturnsDefaultTint() {
        assertEquals(Color.WHITE, BatteryColorManager.getPercentTextColor(false, false, 80, 0f, Color.WHITE))
    }

    @Test
    fun testGetPercentTextColorCriticalBatteryReturnsRed() {
        assertEquals(BatteryColorManager.COLOR_RED, BatteryColorManager.getPercentTextColor(false, false, 5, 0f, Color.WHITE))
    }

    @Test
    fun testRepeatedChargingHueCallsProduceExactHsvColorsWithoutCrossPollution() {
        val hues = listOf(0f, 45f, 120f, 210f, 359f)
        for (hue in hues) {
            val expected = Color.HSVToColor(floatArrayOf(hue, 0.85f, 1.0f))
            assertEquals(expected, BatteryColorManager.getRingColor(true, false, 50, hue))
            assertEquals(expected, BatteryColorManager.getPercentTextColor(true, false, 50, hue, Color.BLACK))
        }
    }
}
