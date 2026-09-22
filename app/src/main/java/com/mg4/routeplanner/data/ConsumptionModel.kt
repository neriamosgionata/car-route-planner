package com.mg4.routeplanner.data

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Speed-dependent consumption model with environmental corrections,
 * in the spirit of ABRP's physics + correction approach.
 */
class ConsumptionModel(
    private val vehicle: VehicleProfile,
    private val calibration: Calibration,
) {

    private val rho = 1.225
    private val g = 9.81

    companion object {
        /** cold-pack DC derate: this factor at 0 °C, rising per °C to 1.0 at 10 °C */
        const val CHARGE_DERATE_MIN = 0.55
        const val CHARGE_DERATE_PER_C = 0.045

        /**
         * Conservative derate on a station's nameplate rating: delivered power
         * sits below the rating (cable, shared stalls, station degradation).
         */
        const val STATION_DELIVERY_FACTOR = 0.9

        /**
         * Divide-by-speed guard (R6): for a positive distance the physics uses
         * at least this speed, so a stopped/crawling segment yields a large but
         * finite energy instead of +Infinity.
         */
        const val MIN_ENERGY_SPEED_KMH = 5.0
    }

    /**
     * kW draw at flat road, given true airspeed (km/h) and temperature.
     */
    fun tractionKw(speedKmh: Double, tempC: Double): Double {
        val v = speedKmh / 3.6
        val aero = 0.5 * rho * vehicle.cdaM2 * v * v
        val rolling = vehicle.massKg * g * vehicle.rollingResistance
        val traction = (aero + rolling) * v / vehicle.drivetrainEfficiency / 1000.0
        return traction + accessoryKw(tempC)
    }

    /** accessory + HVAC + battery thermal load, kW */
    private fun accessoryKw(tempC: Double): Double {
        // cabin HVAC follows ambient temperature; the battery thermal load
        // follows the live pack temperature when OBD provides it
        val packC = batteryTempOverrideC ?: tempC
        return vehicle.baseAuxKw + hvacKw(tempC) + batteryThermalKw(packC)
    }

    /** cabin HVAC load from ambient temperature, kW */
    private fun hvacKw(tempC: Double): Double = when {
        tempC < 10.0 -> vehicle.hvacKw
        tempC < 16.0 -> vehicle.hvacKw * 0.6
        tempC > 28.0 -> vehicle.hvacKw
        else -> 0.2
    }

    /** battery heater load from pack temperature, kW */
    private fun batteryThermalKw(packC: Double): Double = when {
        packC < 10.0 -> vehicle.batteryHeatingKw
        packC < 16.0 -> vehicle.batteryHeatingKw * 0.5
        else -> 0.0
    }

    /** multiplier > 1 when battery is cold (reduced efficiency) */
    private fun coldBatteryFactor(tempC: Double): Double {
        val t = batteryTempOverrideC ?: tempC
        if (t >= 15.0) return 1.0
        return 1.0 + (15.0 - t) * 0.005
    }

    /**
     * Transient live-consumption multiplier used by background re-plans
     * (OBD-driven); 1.0 = off. Volatile: candidates are scored in parallel.
     */
    @Volatile
    var biasOverride: Double = 1.0

    /**
     * Live HV pack temperature (°C) from OBD. When set it replaces the ambient
     * temperature for the battery thermal load and the cold-efficiency derate
     * (a warm pack on a cold day draws far less than the weather implies);
     * cabin HVAC always follows ambient.
     */
    @Volatile
    var batteryTempOverrideC: Double? = null

    /**
     * The model's own flat-90 km/h prediction, kWh/100 km. The user's
     * "my typical consumption" target is scaled against this reference.
     */
    fun referenceKwhPer100km(): Double = rawEnergyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 0.0)

    /** physics without user target / bias (kept pure for the reference) */
    private fun rawEnergyKwh(
        distanceKm: Double,
        speedKmh: Double,
        elevationGainM: Double,
        elevationLossM: Double,
        tempC: Double,
        headwindKmh: Double,
        crosswindKmh: Double = 0.0,
    ): Double {
        if (distanceKm <= 0.0) return 0.0
        // divide-by-speed guard (R6): for positive distance the physics uses at
        // least MIN_ENERGY_SPEED_KMH, so a stopped/crawling segment stays finite
        val groundSpeed = max(speedKmh, MIN_ENERGY_SPEED_KMH)
        // signed projection (KTD7): a tailwind can only reduce drag down to
        // still air — a tailwind faster than the car cannot push it
        val longitudinal = (groundSpeed + headwindKmh).coerceAtLeast(0.0)
        val effectiveAirspeed = hypot(longitudinal, crosswindKmh)
        val flatKwh = tractionKw(effectiveAirspeed, tempC) / groundSpeed * distanceKm
        // lateral airspeed is not free: side drag adds a strictly positive
        // term regardless of which side the wind comes from
        val vLat = crosswindKmh / 3.6
        val crossKwh = 0.5 * rho * vehicle.cdaM2 * vLat * vLat *
            (distanceKm * 1000.0) / vehicle.drivetrainEfficiency / 3.6e6
        val gainKwh = vehicle.massKg * g * elevationGainM / (vehicle.drivetrainEfficiency * 3.6e6)
        val regenKwh = vehicle.massKg * g * elevationLossM * vehicle.regenEfficiency / 3.6e6
        val total = (flatKwh + crossKwh + gainKwh - regenKwh) * coldBatteryFactor(tempC)
        return max(0.0, total)
    }

    /**
     * Energy (kWh) for a route segment.
     * @param headwindKmh signed longitudinal wind: positive = against direction
     *   of travel, negative = tailwind
     * @param crosswindKmh lateral airspeed magnitude, km/h; the side-drag term
     *   squares it, so the sign is irrelevant
     */
    fun energyKwh(
        distanceKm: Double,
        speedKmh: Double,
        elevationGainM: Double,
        elevationLossM: Double,
        tempC: Double,
        headwindKmh: Double,
        crosswindKmh: Double = 0.0,
    ): Double {
        if (distanceKm <= 0.0) return 0.0
        val raw = rawEnergyKwh(
            distanceKm, speedKmh, elevationGainM, elevationLossM, tempC, headwindKmh, crosswindKmh,
        )
        // "my typical consumption" target scales the physics shape to the user's reality
        val target = calibration.typicalConsumptionKwhPer100km(vehicle.id)
        val typicalFactor = if (target != null && target > 0.0) {
            (target / referenceKwhPer100km()).coerceIn(0.6, 1.6)
        } else {
            1.0
        }
        // the learned bias and the live OBD factor compound; cap the product so
        // a double correction can't push the model past the physical envelope
        val combinedBias = (calibration.bias(vehicle.id) * biasOverride).coerceIn(0.6, 1.6)
        return raw * typicalFactor * combinedBias
    }

    /**
     * DC charge time in minutes between two SoC fractions (0..1).
     *
     * @param stationPowerKw the station's nameplate rating, or null when the
     *   caller genuinely has no station data. When given, the delivered power
     *   is the minimum of the vehicle curve and the station's rating reduced
     *   by [STATION_DELIVERY_FACTOR], so a 50 kW stop is modeled slower than
     *   the car's own curve. Null (or a non-positive rating) keeps the legacy
     *   vehicle-curve-only result.
     */
    fun chargeTimeMinutes(socFrom: Double, socTo: Double, stationPowerKw: Double? = null): Double {
        var soc = socFrom
        var minutes = 0.0
        while (soc < socTo) {
            val next = min(soc + 0.01, socTo)
            val mid = (soc + next) / 2
            minutes += (next - soc) * vehicle.batteryUsableKwh /
                effectiveChargePowerKw(mid, stationPowerKw) * 60.0
            soc = next
        }
        return minutes
    }

    /** min(vehicle curve, derated station rating); cold-pack derate on both sides */
    private fun effectiveChargePowerKw(soc: Double, stationPowerKw: Double?): Double {
        val vehiclePower = chargePowerKw(soc)
        if (stationPowerKw == null || stationPowerKw <= 0.0) return vehiclePower
        val stationPower = stationPowerKw * STATION_DELIVERY_FACTOR * chargeTempFactor()
        return min(vehiclePower, stationPower)
    }

    /** cold-pack DC charge derate factor (1.0 when no pack temperature is known) */
    private fun chargeTempFactor(): Double {
        val packC = batteryTempOverrideC ?: return 1.0
        return (CHARGE_DERATE_MIN + CHARGE_DERATE_PER_C * packC)
            .coerceIn(CHARGE_DERATE_MIN, 1.0)
    }

    /**
     * DC charge power kW at given SoC fraction (piecewise-linear curve).
     * When a live pack temperature is available, a cold-pack derate applies:
     * roughly 0.55x at 0 °C rising to full power at 10 °C (approximate, to be
     * refined against real MG4 charging logs).
     */
    fun chargePowerKw(soc: Double): Double = baseChargePowerKw(soc) * chargeTempFactor()

    private fun baseChargePowerKw(soc: Double): Double {
        val curve = vehicle.chargeCurve
        val s = soc.coerceIn(0.0, 1.0)
        if (s <= curve.first().first) return curve.first().second
        if (s >= curve.last().first) return curve.last().second
        for (i in 1 until curve.size) {
            val (x0, y0) = curve[i - 1]
            val (x1, y1) = curve[i]
            if (s <= x1) {
                val t = (s - x0) / (x1 - x0)
                return y0 + t * (y1 - y0)
            }
        }
        return curve.last().second
    }
}
