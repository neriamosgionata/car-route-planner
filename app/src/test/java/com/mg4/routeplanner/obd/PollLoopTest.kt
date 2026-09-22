package com.mg4.routeplanner.obd

import org.junit.Assert.assertEquals
import org.junit.Test

class PollLoopTest {

    @Test
    fun `dt keeps the measured interval instead of clamping it small`() {
        // a slow clone tick (reads + timeout + delay) must not truncate distance
        assertEquals(4.2, clampPollDt(4.2), 1e-9)
        assertEquals(9.0, clampPollDt(9.0), 1e-9)
    }

    @Test
    fun `dt discards absurd gaps from process suspension`() {
        assertEquals(30.0, clampPollDt(45.0), 1e-9)
        assertEquals(30.0, clampPollDt(3600.0), 1e-9)
        assertEquals(0.0, clampPollDt(-3.0), 1e-9)
    }

    @Test
    fun `charge streak needs three consecutive rising samples`() {
        var streak = 0
        streak = nextChargeStreak(streak, 82.0, 60.0, true)
        assertEquals(1, streak)
        streak = nextChargeStreak(streak, 82.1, 60.0, true)
        assertEquals(2, streak)
        streak = nextChargeStreak(streak, 82.2, 60.0, true)
        assertEquals(3, streak)
        assertEquals(true, streak >= ObdService.CHARGE_CONFIRM_SAMPLES)
    }

    @Test
    fun `single glitch sample does not confirm a charging stop`() {
        var streak = nextChargeStreak(0, 82.0, 60.0, true)
        assertEquals(1, streak)
        // next sample back to normal
        streak = nextChargeStreak(streak, 59.5, 60.0, true)
        assertEquals(0, streak)
        // two glitches in a row are still below the threshold
        streak = nextChargeStreak(streak, 82.0, 60.0, true)
        streak = nextChargeStreak(streak, 58.0, 60.0, true)
        assertEquals(0, streak)
    }

    @Test
    fun `charge streak resets when not navigating or without readings`() {
        assertEquals(0, nextChargeStreak(2, 82.0, 60.0, false))
        assertEquals(0, nextChargeStreak(2, null, 60.0, true))
        assertEquals(0, nextChargeStreak(2, 82.0, null, true))
    }

    @Test
    fun `small rises below the threshold do not count`() {
        assertEquals(0, nextChargeStreak(0, 61.5, 60.0, true))
        assertEquals(1, nextChargeStreak(0, 62.5, 60.0, true))
    }

    @Test
    fun `trip calibration requires a near-complete continuous drive`() {
        assertEquals(true, isTripCalibratable(190.0, 200.0, false))
        // charging stops invalidate the whole-trip comparison
        assertEquals(false, isTripCalibratable(200.0, 200.0, true))
        // partial drive: 80% of the plan is not enough
        assertEquals(false, isTripCalibratable(160.0, 200.0, false))
        // too short to be meaningful even if the plan is short too
        assertEquals(false, isTripCalibratable(15.0, 15.0, false))
        // degenerate plan
        assertEquals(false, isTripCalibratable(100.0, 0.0, false))
    }

    @Test
    fun `HV energy is trusted only when it agrees with the SoC estimate`() {
        assertEquals(true, isHvEnergyPlausible(10.0, 10.0))
        // inverted sign convention on the current PID
        assertEquals(false, isHvEnergyPlausible(-3.0, 10.0))
        assertEquals(false, isHvEnergyPlausible(0.0, 10.0))
        // far below / far above the SoC estimate
        assertEquals(false, isHvEnergyPlausible(3.0, 10.0))
        assertEquals(false, isHvEnergyPlausible(30.0, 10.0))
        // no SoC reference at all
        assertEquals(false, isHvEnergyPlausible(10.0, 0.0))
    }
}
