package com.mg4.routeplanner.data

import kotlin.math.max
import kotlin.math.min

/**
 * Speed-dependent consumption model with environmental corrections,
 * in the spirit of ABRP's physics + correction approach.
 */
class ConsumptionModel(
    private val vehicle: VehicleProfile,
    private val calibration: CalibrationStore,
) {

    private val rho = 1.225
    private val g = 9.81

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
        var load = vehicle.baseAuxKw
        load += when {
            tempC < 10.0 -> vehicle.hvacKw + vehicle.batteryHeatingKw
            tempC < 16.0 -> vehicle.hvacKw * 0.6 + vehicle.batteryHeatingKw * 0.5
            tempC > 28.0 -> vehicle.hvacKw
            else -> 0.2
        }
        return load
    }

    /** multiplier > 1 when battery is cold (reduced efficiency) */
    private fun coldBatteryFactor(tempC: Double): Double {
        if (tempC >= 15.0) return 1.0
        return 1.0 + (15.0 - tempC) * 0.005
    }

    /**
     * Energy (kWh) for a route segment.
     * @param headwindKmh positive = against direction of travel
     */
    fun energyKwh(
        distanceKm: Double,
        speedKmh: Double,
        elevationGainM: Double,
        elevationLossM: Double,
        tempC: Double,
        headwindKmh: Double,
    ): Double {
        if (distanceKm <= 0.0) return 0.0
        val effectiveSpeed = speedKmh + headwindKmh
        val flatKwh = tractionKw(effectiveSpeed, tempC) / speedKmh * distanceKm
        val gainKwh = vehicle.massKg * g * elevationGainM / (vehicle.drivetrainEfficiency * 3.6e6)
        val regenKwh = vehicle.massKg * g * elevationLossM * vehicle.regenEfficiency / 3.6e6
        val total = (flatKwh + gainKwh - regenKwh) * calibration.bias(vehicle.id) * coldBatteryFactor(tempC)
        return max(0.0, total)
    }

    /** DC charge time in minutes between two SoC fractions (0..1). */
    fun chargeTimeMinutes(socFrom: Double, socTo: Double): Double {
        var soc = socFrom
        var minutes = 0.0
        while (soc < socTo) {
            val next = min(soc + 0.01, socTo)
            val mid = (soc + next) / 2
            minutes += (next - soc) * vehicle.batteryUsableKwh / chargePowerKw(mid) * 60.0
            soc = next
        }
        return minutes
    }

    /** DC charge power kW at given SoC fraction (piecewise-linear curve). */
    fun chargePowerKw(soc: Double): Double {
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
