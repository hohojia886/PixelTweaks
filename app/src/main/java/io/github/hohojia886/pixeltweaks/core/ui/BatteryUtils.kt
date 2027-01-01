package io.github.hohojia886.pixeltweaks.core.ui

import io.github.hohojia886.pixeltweaks.core.logging.Logger
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.round

/**
 * Data class representing parsed hardware battery telemetry from Linux sysfs nodes.
 *
 * Holds real-time metrics including voltage, current, power, capacity, resistance, and serial manufacture dates.
 */
data class BatteryData(
    val status: String = "N/A",
    val voltageMv: Int = -1,
    val currentMa: Int = 0,
    val powerWatts: Float = 0f,
    val currentChargeMah: Int = -1,
    val maxChargeVoltageMv: Int = -1,
    val maxChargeCurrentMa: Int = -1,
    val cycles: Int = -1,
    val ratedMah: Int = -1,
    val estMah: Int = -1,
    val calculatedHealthCap: Int = -1,
    val healthCapIndex: Int = -1,
    val overallHealth: String = "N/A",
    val tempCelsius: Float = Float.NaN,
    val resAvgMilli: Float = -1f,
    val resNowMilli: Float = -1f,
    val healthImpIndex: Int = -1,
    val serialNumber: String = "N/A",
    val firstUsageDate: String = "N/A",
    val batteryAge: String = "N/A",
    val aafvMilli: Int = -1,
)

/**
 * Utility for fetching low-level hardware battery metrics from Linux sysfs nodes using Root shell commands.
 */
object BatteryUtils {

    private const val TAG = "Battery"
    private const val SHELL_TIMEOUT_SECONDS = 3L
    private const val MAX_STDOUT_CHARS = 16_384
    private const val READER_JOIN_TIMEOUT_MS = 500L
    private const val DELIMITER = "===PXTK==="
    private val SERIAL_DATE_REGEX = Regex("(20[23][0-9])(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])")

    private val SYSFS_SCRIPT = """
        s="/sys/class/power_supply/battery"
        for n in status voltage_now current_now charge_counter constant_charge_voltage constant_charge_current cycle_count charge_full_design charge_full health_capacity_index health temp resistance_avg resistance health_impedance_index serial_number aafv_offset; do
            v=""
            [ -r "${'$'}s/${'$'}n" ] && IFS= read -r v < "${'$'}s/${'$'}n" 2>/dev/null
            printf '%s\n$DELIMITER\n' "${'$'}v"
        done
    """.trimIndent()

    /**
     * Executes a Root shell script to read battery sysfs nodes (`/sys/class/power_supply/battery`)
     * with a bounded 3-second timeout and zero external `cat` forks.
     *
     * @return Populated [BatteryData] containing parsed metrics, or default placeholder values on failure or timeout.
     */
    fun fetchBatteryInfoWithRoot(): BatteryData =
        fetchBatteryInfoWithCommand(listOf("su", "-c", SYSFS_SCRIPT), SHELL_TIMEOUT_SECONDS)

    /**
     * Executes [command] with discarded stderr, concurrent bounded stdout draining, exit-code
     * validation, and clean interrupt/timeout teardown.
     */
    internal fun fetchBatteryInfoWithCommand(
        command: List<String>,
        timeoutSeconds: Long = SHELL_TIMEOUT_SECONDS,
    ): BatteryData {
        var process: Process? = null
        var readerThread: Thread? = null
        return try {
            val proc = ProcessBuilder(command)
                .redirectError(java.io.File("/dev/null"))
                .start()
            process = proc
            runCatching { proc.outputStream.close() }

            val stdoutBuf = StringBuilder()
            val reader = Thread({
                runCatching {
                    proc.inputStream.bufferedReader().use { br ->
                        val chunk = CharArray(1024)
                        while (true) {
                            val read = br.read(chunk)
                            if (read < 0) break
                            val remaining = MAX_STDOUT_CHARS - stdoutBuf.length
                            if (remaining > 0) {
                                stdoutBuf.append(chunk, 0, minOf(read, remaining))
                            }
                        }
                    }
                }
            }, "PXTK_BatteryRead").apply {
                isDaemon = true
                start()
            }
            readerThread = reader

            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                Logger.w(TAG, "Timeout", "Root battery sysfs query timed out after ${timeoutSeconds}s")
                return BatteryData()
            }

            reader.join(READER_JOIN_TIMEOUT_MS)
            val exitCode = proc.exitValue()
            if (exitCode != 0) {
                Logger.w(TAG, "Error", "Root battery sysfs query exited with status $exitCode")
                return BatteryData()
            }

            parseBatteryOutput(stdoutBuf.toString().trim())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            process?.destroyForcibly()
            Logger.d(TAG, "Cancelled", "Root battery sysfs query interrupted")
            BatteryData()
        } catch (e: VirtualMachineError) {
            throw e
        } catch (t: Throwable) {
            Logger.e(TAG, "Error", "Failed to fetch battery info via Root shell", t)
            BatteryData()
        } finally {
            process?.let { proc ->
                if (proc.isAlive) proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
                runCatching { proc.outputStream.close() }
            }
            readerThread?.interrupt()
        }
    }

    /**
     * Parses delimited sysfs node output lines into a structured [BatteryData] instance.
     */
    internal fun parseBatteryOutput(rawStdout: String): BatteryData {
        if (rawStdout.isBlank() || !rawStdout.contains(DELIMITER)) return BatteryData()
        val parts = rawStdout.split(DELIMITER).map { it.trim() }

        val status = parts.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: "N/A"
        val voltageUv = parts.getOrNull(1)?.toIntOrNull() ?: -1
        val currentUa = parts.getOrNull(2)?.toIntOrNull() ?: 0
        val chargeCounterUah = parts.getOrNull(3)?.toIntOrNull() ?: -1
        val maxVoltageUv = parts.getOrNull(4)?.toIntOrNull() ?: -1
        val maxCurrentUa = parts.getOrNull(5)?.toIntOrNull() ?: -1

        val cycles = parts.getOrNull(6)?.toIntOrNull() ?: -1
        val ratedMicroAh = parts.getOrNull(7)?.toIntOrNull() ?: -1
        val estMicroAh = parts.getOrNull(8)?.toIntOrNull() ?: -1
        val healthCapIndex = parts.getOrNull(9)?.toIntOrNull() ?: -1
        val overallHealth = parts.getOrNull(10)?.takeIf { it.isNotEmpty() } ?: "N/A"
        val tempTenths = parts.getOrNull(11)?.toFloatOrNull()
        val resAvgMicro = parts.getOrNull(12)?.toFloatOrNull() ?: -1f
        val resNowMicro = parts.getOrNull(13)?.toFloatOrNull() ?: -1f
        val healthImpIndex = parts.getOrNull(14)?.toIntOrNull() ?: -1
        val serialNum = parts.getOrNull(15)?.takeIf { it.isNotEmpty() } ?: "N/A"
        val aafvMicro = parts.getOrNull(16)?.toIntOrNull() ?: -1

        val voltageMv = if (voltageUv > 0) voltageUv / 1000 else -1
        val currentMa = currentUa / 1000
        val powerWatts = if (voltageMv > 0) (voltageMv.toFloat() * currentMa.toFloat()) / 1_000_000.0f else 0f
        val currentChargeMah = if (chargeCounterUah > 0) chargeCounterUah / 1000 else -1
        val maxChargeVoltageMv = if (maxVoltageUv > 0) maxVoltageUv / 1000 else -1
        val maxChargeCurrentMa = if (maxCurrentUa > 0) maxCurrentUa / 1000 else -1

        val ratedMah = if (ratedMicroAh > 10000) ratedMicroAh / 1000 else ratedMicroAh
        val estMah = if (estMicroAh > 10000) estMicroAh / 1000 else estMicroAh
        val calculatedHealthCap = if (ratedMah > 0 && estMah > 0) {
            round((estMah * 100.0) / ratedMah).toInt().coerceIn(0, 100)
        } else -1

        val tempCelsius = if (tempTenths != null && tempTenths in -500f..1500f) tempTenths / 10.0f else Float.NaN
        val resAvgMilli = if (resAvgMicro > 0) resAvgMicro / 1000.0f else -1f
        val resNowMilli = if (resNowMicro > 0) resNowMicro / 1000.0f else -1f
        val aafvMilli = if (aafvMicro > 0) aafvMicro / 1000 else aafvMicro

        val (firstUsageDate, batteryAge) = parseDateFromSerialNumber(serialNum)

        return BatteryData(
            status = status,
            voltageMv = voltageMv,
            currentMa = currentMa,
            powerWatts = powerWatts,
            currentChargeMah = currentChargeMah,
            maxChargeVoltageMv = maxChargeVoltageMv,
            maxChargeCurrentMa = maxChargeCurrentMa,
            cycles = cycles,
            ratedMah = ratedMah,
            estMah = estMah,
            calculatedHealthCap = calculatedHealthCap,
            healthCapIndex = healthCapIndex,
            overallHealth = overallHealth,
            tempCelsius = tempCelsius,
            resAvgMilli = resAvgMilli,
            resNowMilli = resNowMilli,
            healthImpIndex = healthImpIndex,
            serialNumber = serialNum,
            firstUsageDate = firstUsageDate,
            batteryAge = batteryAge,
            aafvMilli = aafvMilli,
        )
    }

    /**
     * Parses the manufacturing date and calculates approximate age from the battery serial number.
     * Matches `yyyyMMdd` patterns (`2020..2039`) inside [serial] and formats elapsed duration.
     *
     * @param serial Raw battery serial string read from sysfs.
     * @return Pair of `(formattedDate, ageString)`, or `("N/A", "N/A")` if unavailable or unparseable.
     */
    fun parseDateFromSerialNumber(serial: String): Pair<String, String> {
        if (serial.isEmpty() || serial == "N/A") return Pair("N/A", "N/A")

        val match = SERIAL_DATE_REGEX.find(serial) ?: return Pair("N/A", "N/A")

        return runCatching {
            val dateStr = match.value
            val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply { isLenient = false }
            val date = sdf.parse(dateStr) ?: return Pair("N/A", "N/A")

            val formattedDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)
            val diffMs = System.currentTimeMillis() - date.time
            val totalDays = (diffMs / (1000L * 60 * 60 * 24)).toInt().coerceAtLeast(0)

            val years = totalDays / 365
            val remDays = totalDays % 365
            val months = remDays / 30
            val days = remDays % 30

            Pair(formattedDate, "${years}y ${months}m ${days}d")
        }.onFailure { e ->
            Logger.e(TAG, "Error", "Failed parsing battery manufacture date from serial [$serial]", e)
        }.getOrDefault(Pair("N/A", "N/A"))
    }
}
