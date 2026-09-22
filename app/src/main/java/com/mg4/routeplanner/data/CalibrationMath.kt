package com.mg4.routeplanner.data

/**
 * Mutation math for the learned per-vehicle consumption bias, extracted from
 * [CalibrationStore.observe] so it is testable without Android SharedPreferences.
 */

/** weight of a new observation in the EMA */
internal const val CALIBRATION_ALPHA = 0.05

/** the observation ratio (actual / predicted) is clamped to this envelope before mixing */
internal const val CALIBRATION_RATIO_MIN = 0.6
internal const val CALIBRATION_RATIO_MAX = 1.6

/** the stored bias is clamped to this envelope */
internal const val CALIBRATION_BIAS_MIN = 0.7
internal const val CALIBRATION_BIAS_MAX = 1.5

/**
 * Next bias after observing predicted vs actual energy, or null when the
 * observation is unusable (non-positive energy).
 */
internal fun nextCalibrationBias(
    current: Double,
    predictedKwh: Double,
    actualKwh: Double,
): Double? {
    if (predictedKwh <= 0.0 || actualKwh <= 0.0) return null
    val ratio = (actualKwh / predictedKwh).coerceIn(CALIBRATION_RATIO_MIN, CALIBRATION_RATIO_MAX)
    return (current * (1.0 - CALIBRATION_ALPHA) + CALIBRATION_ALPHA * ratio)
        .coerceIn(CALIBRATION_BIAS_MIN, CALIBRATION_BIAS_MAX)
}
