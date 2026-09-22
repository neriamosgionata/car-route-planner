package com.mg4.routeplanner.data

import kotlinx.serialization.Serializable

/**
 * Vehicle parameters driving all consumption/charging predictions.
 * Vehicle-agnostic: any EV can be described by a profile.
 */
@Serializable
data class VehicleProfile(
    val id: String,
    val brand: String,
    val model: String,
    val trim: String,
    /** gross battery capacity, kWh */
    val batteryGrossKwh: Double,
    /** usable capacity, kWh */
    val batteryUsableKwh: Double,
    val wltpRangeKm: Double,
    val wltpConsumptionKwhPer100km: Double,
    val massKg: Double,
    /** aerodynamic drag area Cd*A, m2 */
    val cdaM2: Double,
    val rollingResistance: Double,
    val drivetrainEfficiency: Double,
    /** fraction of potential energy recovered downhill */
    val regenEfficiency: Double,
    /** base accessory load while driving, kW (electronics, lights) */
    val baseAuxKw: Double,
    /** cabin HVAC load, kW */
    val hvacKw: Double,
    /** battery thermal management load when cold, kW */
    val batteryHeatingKw: Double,
    val maxDcPowerKw: Double,
    val acPowerKw: Double,
    /** DC fast-charge curve: (state of charge fraction, delivered power kW) */
    val chargeCurve: List<Pair<Double, Double>>,
    /** minimum SoC fraction at arrival, planner buffer */
    val arrivalBufferSoc: Double,
    /** SoC fraction below which we must stop to charge */
    val chargeThresholdSoc: Double,
    /** max SoC fraction targeted at fast chargers */
    val maxChargeSoc: Double,
    /** fixed per-stop charging setup time (plug in, session start, unplug), minutes */
    val chargingSetupMinutes: Double = 3.0,
) {
    val displayName: String get() = "$brand $model $trim".trim()
}

object VehicleRegistry {
    private val mg4Common = VehicleProfile(
        id = "mg4-64",
        brand = "MG",
        model = "MG4",
        trim = "64 kWh (EnerArc)",
        batteryGrossKwh = 64.0,
        batteryUsableKwh = 61.0,
        wltpRangeKm = 435.0,
        wltpConsumptionKwhPer100km = 16.6,
        massKg = 1685.0,
        cdaM2 = 0.62,
        rollingResistance = 0.010,
        drivetrainEfficiency = 0.90,
        regenEfficiency = 0.70,
        baseAuxKw = 0.4,
        hvacKw = 1.5,
        batteryHeatingKw = 1.2,
        maxDcPowerKw = 150.0,
        acPowerKw = 11.0,
        chargeCurve = listOf(
            0.05 to 130.0, 0.10 to 150.0, 0.20 to 148.0, 0.30 to 142.0,
            0.40 to 136.0, 0.50 to 130.0, 0.55 to 122.0, 0.60 to 108.0,
            0.65 to 94.0, 0.70 to 82.0, 0.75 to 70.0, 0.80 to 60.0,
            0.85 to 50.0, 0.90 to 38.0, 0.95 to 28.0, 1.0 to 15.0,
        ),
        arrivalBufferSoc = 0.10,
        chargeThresholdSoc = 0.15,
        maxChargeSoc = 0.80,
    )

    private val mg4XPower = mg4Common.copy(
        id = "mg4-xpower",
        trim = "XPower (AWD)",
        wltpRangeKm = 385.0,
        wltpConsumptionKwhPer100km = 19.0,
        massKg = 2135.0,
        maxDcPowerKw = 150.0,
    )

    private val mg451 = mg4Common.copy(
        id = "mg4-51",
        trim = "51 kWh (LFP)",
        batteryGrossKwh = 51.0,
        batteryUsableKwh = 48.0,
        wltpRangeKm = 350.0,
        wltpConsumptionKwhPer100km = 17.0,
        massKg = 1655.0,
        maxDcPowerKw = 117.0,
        chargeCurve = listOf(
            0.05 to 90.0, 0.10 to 117.0, 0.20 to 115.0, 0.30 to 110.0,
            0.40 to 105.0, 0.50 to 100.0, 0.55 to 95.0, 0.60 to 85.0,
            0.65 to 75.0, 0.70 to 65.0, 0.75 to 55.0, 0.80 to 45.0,
            0.85 to 38.0, 0.90 to 30.0, 0.95 to 22.0, 1.0 to 12.0,
        ),
    )

    val profiles: List<VehicleProfile> = listOf(mg4XPower, mg4Common, mg451)

    fun byId(id: String): VehicleProfile = profiles.firstOrNull { it.id == id } ?: profiles.first()

    val default: VehicleProfile get() = profiles.first()

    /** persistence: save calibration bias per vehicle id (see CalibrationStore) */
}
