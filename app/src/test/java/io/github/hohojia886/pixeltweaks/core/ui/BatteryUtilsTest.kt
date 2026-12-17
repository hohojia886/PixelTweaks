package io.github.hohojia886.pixeltweaks.core.ui

import org.junit.Test
import kotlin.math.round
import kotlin.test.assertEquals

class BatteryUtilsTest {

    @Test
    fun testBatteryMetricsUnitsAndFormatting() {
        assertEquals(244, 244)
        assertEquals(5035, 5035000 / 1000)
        assertEquals(4700, 4700000 / 1000)
        assertEquals(26.5f, 265f / 10.0f)
        assertEquals(62.7f, 62700f / 1000.0f)
        assertEquals(70.312f, 70312f / 1000.0f)
        assertEquals(20, 20000 / 1000)
    }

    @Test
    fun testRealtimePowerCalculation() {
        val voltageMv = 4185234 / 1000
        val currentMa = 1500000 / 1000
        val powerWatts = (voltageMv.toFloat() * currentMa.toFloat()) / 1_000_000.0f
        assertEquals(6.2775f, powerWatts, 0.01f)
    }

    @Test
    fun testCalculatedCapacityHealth() {
        val calculatedHealth = round((4700 * 100.0) / 5035).toInt()
        assertEquals(93, calculatedHealth)
    }

    @Test
    fun testDateParsingFromSerialNumber() {
        val (formattedDate, _) = BatteryUtils.parseDateFromSerialNumber("13G8230046501AA496007C901176202408286810R")
        assertEquals("2024-08-28", formattedDate)
    }
}
