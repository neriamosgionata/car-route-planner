package com.mg4.routeplanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationMathTest {

    @Test
    fun `non-positive energies produce no update`() {
        assertNull(nextCalibrationBias(1.0, 0.0, 10.0))
        assertNull(nextCalibrationBias(1.0, 10.0, 0.0))
        assertNull(nextCalibrationBias(1.0, -1.0, 10.0))
        assertNull(nextCalibrationBias(1.0, 10.0, -1.0))
    }

    @Test
    fun `observation ratio is clamped before mixing`() {
        // 5x actual/predicted would otherwise blow the EMA up
        val high = nextCalibrationBias(1.0, 10.0, 50.0)!!
        assertEquals(1.0 * 0.95 + 0.05 * 1.6, high, 1e-12)
        val low = nextCalibrationBias(1.0, 10.0, 1.0)!!
        assertEquals(1.0 * 0.95 + 0.05 * 0.6, low, 1e-12)
    }

    @Test
    fun `matching observation leaves the bias unchanged`() {
        assertEquals(1.0, nextCalibrationBias(1.0, 10.0, 10.0)!!, 1e-12)
    }

    @Test
    fun `update applies the EMA weight`() {
        val next = nextCalibrationBias(1.2, 10.0, 11.0)!!
        assertEquals(1.2 * 0.95 + 0.05 * 1.1, next, 1e-12)
    }

    @Test
    fun `result is clamped to the calibration envelope`() {
        // a long run of optimistic observations converges at the floor
        var bias = 1.0
        repeat(500) { bias = nextCalibrationBias(bias, 100.0, 40.0)!! }
        assertEquals(0.7, bias, 1e-12)
        repeat(500) { bias = nextCalibrationBias(bias, 100.0, 200.0)!! }
        assertEquals(1.5, bias, 1e-12)
    }

    @Test
    fun `updated bias survives the float storage round-trip`() {
        val updated = nextCalibrationBias(1.1, 10.0, 11.5)!!
        val stored = updated.toFloat().toDouble()
        assertEquals(updated, stored, 1e-6)
    }

    @Test
    fun `a converging observation sequence moves toward the target`() {
        var bias = 1.0
        repeat(30) { bias = nextCalibrationBias(bias, 100.0, 120.0)!! }
        assertTrue(bias > 1.1)
        assertTrue(bias < 1.2)
    }
}
