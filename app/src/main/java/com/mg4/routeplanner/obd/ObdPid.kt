package com.mg4.routeplanner.obd

/**
 * OBD-II PID definitions with formulas.
 * Standard mode 0x01 PIDs work on most ELM327 adapters.
 * MG4-specific values (mode 0x22 UDS) are candidates from the EV OBD community —
 * verify against your car and adjust in the UI ("candidate" flag).
 */
enum class ObdPid(
    val label: String,
    val request: String,
    val responsePrefix: String,
    val byteCount: Int,
    val unit: String,
    val isCandidate: Boolean = false,
) {
    RPM("Engine RPM", "010C", "41 0C", 2, "rpm"),
    SPEED("Vehicle speed", "010D", "41 0D", 1, "km/h"),
    COOLANT("Coolant temp", "0105", "41 05", 1, "°C"),
    VOLTAGE("12V voltage", "0142", "41 42", 2, "V"),
    FUEL_LEVEL("Fuel level / SoC", "012F", "41 2F", 1, "%", isCandidate = true),
    BATTERY_VOLTAGE("HV battery voltage", "015E", "41 5E", 2, "V", isCandidate = true),
    BATTERY_CURRENT("HV battery current", "015F", "41 5F", 2, "A", isCandidate = true),
    BATTERY_TEMP("Battery temp", "015C", "41 5C", 1, "°C", isCandidate = true),

    // MG4 community-documented UDS requests (mode 0x22) — verify per car.
    SOC_MG4_A("SoC (MG4 22 0A01)", "22 0A01", "62 0A01", 2, "%", isCandidate = true),
    SOC_MG4_B("SoC (MG4 22 0B01)", "22 0B01", "62 0B01", 1, "%", isCandidate = true),
    SOC_MG4_C("SoC (MG4 22 0A04)", "22 0A04", "62 0A04", 2, "%", isCandidate = true),
    ;

    /** Parses a raw ELM response line (already stripped) into a numeric value, or null. */
    fun parse(payload: String): Double? {
        val hex = payload.replace(" ", "").trim()
        if (!hex.startsWith(responsePrefix.replace(" ", ""))) return null
        val bytes = hex.removePrefix(responsePrefix.replace(" ", ""))
        if (bytes.length < byteCount * 2) return null
        return when (this) {
            RPM -> {
                val a = bytes.substring(0, 2).toIntOrNull(16) ?: return null
                val b = bytes.substring(2, 4).toIntOrNull(16) ?: return null
                (a * 256 + b) / 4.0
            }
            SPEED, COOLANT, FUEL_LEVEL -> bytes.substring(0, 2).toIntOrNull(16)?.toDouble()
            VOLTAGE, BATTERY_VOLTAGE -> {
                val a = bytes.substring(0, 2).toIntOrNull(16) ?: return null
                val b = bytes.substring(2, 4).toIntOrNull(16) ?: return null
                (a * 256 + b) / 1000.0
            }
            BATTERY_CURRENT -> {
                val a = bytes.substring(0, 2).toIntOrNull(16) ?: return null
                val b = bytes.substring(2, 4).toIntOrNull(16) ?: return null
                ((a * 256 + b) - 32768) / 100.0
            }
            BATTERY_TEMP -> (bytes.substring(0, 2).toIntOrNull(16) ?: return null) - 40.0
            SOC_MG4_A, SOC_MG4_C -> {
                val a = bytes.substring(0, 2).toIntOrNull(16) ?: return null
                val b = bytes.substring(2, 4).toIntOrNull(16) ?: return null
                (a * 256 + b) / 10.0
            }
            SOC_MG4_B -> bytes.substring(0, 2).toIntOrNull(16)?.toDouble()
        }
    }
}
