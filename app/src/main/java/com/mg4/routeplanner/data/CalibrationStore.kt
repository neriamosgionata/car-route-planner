package com.mg4.routeplanner.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Self-calibration: the app compares predicted vs actual energy use and
 * adjusts a per-vehicle bias multiplier (this is the core of ABRP-style
 * accuracy improvement over time).
 */
class CalibrationStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("calibration", Context.MODE_PRIVATE)

    private val alpha = 0.05

    /** Bias multiplier applied to predicted consumption. 1.0 = model neutral. */
    fun bias(vehicleId: String): Double =
        prefs.getFloat("bias_$vehicleId", 1.0f).toDouble()

    /**
     * User-set "my typical consumption" in kWh/100 km, or null = use the
     * physics model as-is. The model is scaled so its flat-90 prediction
     * matches this target; OBD-learned bias refines on top of it.
     */
    fun typicalConsumptionKwhPer100km(vehicleId: String): Double? =
        prefs.getFloat("typical_$vehicleId", -1f).takeIf { it > 0f }?.toDouble()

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
