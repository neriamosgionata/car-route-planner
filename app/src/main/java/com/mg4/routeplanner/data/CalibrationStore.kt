package com.mg4.routeplanner.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Read side of the calibration state consumed by the physics model.
 * Kept as an interface so [ConsumptionModel] and the planner can be unit
 * tested without an Android Context.
 */
interface Calibration {
    /** Bias multiplier applied to predicted consumption. 1.0 = model neutral. */
    fun bias(vehicleId: String): Double

    /** User-set "my typical consumption" in kWh/100 km, or null when unset. */
    fun typicalConsumptionKwhPer100km(vehicleId: String): Double?
}

/**
 * Self-calibration: the app compares predicted vs actual energy use and
 * adjusts a per-vehicle bias multiplier (this is the core of ABRP-style
 * accuracy improvement over time).
 */
class CalibrationStore(context: Context) : Calibration {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("calibration", Context.MODE_PRIVATE)

    private val alpha = 0.05

    companion object {
        /** baseline "my typical consumption" (kWh/100 km) when the user set nothing */
        const val DEFAULT_TYPICAL_KWH_PER_100KM = 15.5
    }

    /** Bias multiplier applied to predicted consumption. 1.0 = model neutral. */
    override fun bias(vehicleId: String): Double =
        prefs.getFloat("bias_$vehicleId", 1.0f).toDouble()

    /**
     * User-set "my typical consumption" in kWh/100 km, or the default when
     * unset. The model is scaled so its flat-90 prediction matches this
     * target; OBD-learned bias refines on top of it.
     */
    override fun typicalConsumptionKwhPer100km(vehicleId: String): Double? =
        prefs.getFloat("typical_$vehicleId", -1f).takeIf { it > 0f }?.toDouble()
            ?: DEFAULT_TYPICAL_KWH_PER_100KM

    fun setTypicalConsumption(vehicleId: String, value: Double?) {
        if (value == null) {
            prefs.edit().remove("typical_$vehicleId").apply()
        } else {
            prefs.edit().putFloat("typical_$vehicleId", value.toFloat()).apply()
        }
    }

    /**
     * Feed back an observed trip: predictedKwh vs actualKwh.
     * bias_new = bias * (1 - alpha) + alpha * (actual / predicted)
     */
    fun observe(vehicleId: String, predictedKwh: Double, actualKwh: Double) {
        if (predictedKwh <= 0.0 || actualKwh <= 0.0) return
        val ratio = (actualKwh / predictedKwh).coerceIn(0.6, 1.6)
        val current = bias(vehicleId)
        val updated = (current * (1.0 - alpha) + alpha * ratio).coerceIn(0.7, 1.5)
        prefs.edit().putFloat("bias_$vehicleId", updated.toFloat()).apply()
    }

    fun reset(vehicleId: String) {
        prefs.edit().remove("bias_$vehicleId").apply()
    }
}
