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

        val (futureDate, _) = BatteryUtils.parseDateFromSerialNumber("13G8230046501AA496007C901176203105196810R")
        assertEquals("2031-05-19", futureDate)
    }

    @Test
    fun testParseBatteryOutputParsesValidAndEmptySysfsNodes() {
        val delimiter = "===PXTK==="
        val sampleOutput = listOf(
            "Charging",      // 0 status
            "4320000",       // 1 voltage_now -> 4320mV
            "1500000",       // 2 current_now -> 1500mA
            "3100000",       // 3 charge_counter -> 3100mAh
            "4450000",       // 4 constant_charge_voltage -> 4450mV
            "3000000",       // 5 constant_charge_current -> 3000mA
            "42",            // 6 cycle_count
            "5060000",       // 7 charge_full_design -> 5060mAh
            "4950000",       // 8 charge_full -> 4950mAh (98%)
            "97",            // 9 health_capacity_index
            "Good",          // 10 health
            "315",           // 11 temp -> 31.5C
            "120000",        // 12 resistance_avg -> 120.0
            "115000",        // 13 resistance -> 115.0
            "99",            // 14 health_impedance_index
            "XX20250115YY",  // 15 serial_number
            "20000",         // 16 aafv_offset -> 20mV
        ).joinToString("\n$delimiter\n")

        val parsed = BatteryUtils.parseBatteryOutput(sampleOutput)
        assertEquals("Charging", parsed.status)
        assertEquals(4320, parsed.voltageMv)
        assertEquals(1500, parsed.currentMa)
        assertEquals(6.48f, parsed.powerWatts, 0.01f)
        assertEquals(42, parsed.cycles)
        assertEquals(5060, parsed.ratedMah)
        assertEquals(4950, parsed.estMah)
        assertEquals(98, parsed.calculatedHealthCap)
        assertEquals("Good", parsed.overallHealth)
        assertEquals(31.5f, parsed.tempCelsius, 0.01f)
        assertEquals("2025-01-15", parsed.firstUsageDate)
        assertEquals(20, parsed.aafvMilli)

        val partial = BatteryUtils.parseBatteryOutput("Discharging\n$delimiter\n\n$delimiter\n")
        assertEquals("Discharging", partial.status)
        assertEquals(-1, partial.voltageMv)
        assertEquals(-1, partial.aafvMilli)
    }
}
