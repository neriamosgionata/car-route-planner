package com.mg4.routeplanner

import com.mg4.routeplanner.data.Calibration

/** Deterministic Calibration for unit tests (no Android Context needed). */
class FakeCalibration(
    private val biasValue: Double = 1.0,
    private val typical: Double? = null,
) : Calibration {
    override fun bias(vehicleId: String): Double = biasValue
    override fun typicalConsumptionKwhPer100km(vehicleId: String): Double? = typical
}
