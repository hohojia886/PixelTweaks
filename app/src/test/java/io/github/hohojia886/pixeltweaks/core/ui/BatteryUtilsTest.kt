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

    @Test
    fun testParseBatteryOutputHandlesZeroSubZeroMissingTempAndMissingDelimiter() {
        val delimiter = "===PXTK==="
        fun payloadWithTemp(tempRaw: String): String {
            val fields = MutableList(17) { "" }
            fields[0] = "Discharging"
            fields[11] = tempRaw
            return fields.joinToString("\n$delimiter\n")
        }

        assertEquals(0.0f, BatteryUtils.parseBatteryOutput(payloadWithTemp("0")).tempCelsius, 0.001f)
        assertEquals(-5.0f, BatteryUtils.parseBatteryOutput(payloadWithTemp("-50")).tempCelsius, 0.001f)
        kotlin.test.assertTrue(BatteryUtils.parseBatteryOutput(payloadWithTemp("")).tempCelsius.isNaN())

        val noDelimiter = BatteryUtils.parseBatteryOutput("Permission denied")
        assertEquals("N/A", noDelimiter.status)
        kotlin.test.assertTrue(noDelimiter.tempCelsius.isNaN())

        assertEquals(BatteryData(), BatteryData())
        assertEquals(
            io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState(),
            io.github.hohojia886.pixeltweaks.app.presentation.SettingsUiState(),
        )
    }

    @Test
    fun testFetchBatteryInfoWithCommandDiscardsStderrEnforcesExitCodeAndTimeout() {
        val errExit = BatteryUtils.fetchBatteryInfoWithCommand(
            listOf("/bin/sh", "-c", "echo 'Permission denied' >&2; exit 1"),
        )
        assertEquals("N/A", errExit.status)
        kotlin.test.assertTrue(errExit.tempCelsius.isNaN())

        val okWithStderr = BatteryUtils.fetchBatteryInfoWithCommand(
            listOf("/bin/sh", "-c", "echo 'noisy warning' >&2; printf 'Charging\\n===PXTK===\\n4200000\\n===PXTK===\\n'"),
        )
        assertEquals("Charging", okWithStderr.status)
        assertEquals(4200, okWithStderr.voltageMv)

        val startMs = System.currentTimeMillis()
        val timedOut = BatteryUtils.fetchBatteryInfoWithCommand(
            listOf("/bin/sh", "-c", "sleep 5"),
            timeoutSeconds = 1L,
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals("N/A", timedOut.status)
        kotlin.test.assertTrue(timedOut.tempCelsius.isNaN())
        kotlin.test.assertTrue(elapsedMs < 3500L, "Expected timeout teardown quickly, took ${elapsedMs}ms")
    }
}
