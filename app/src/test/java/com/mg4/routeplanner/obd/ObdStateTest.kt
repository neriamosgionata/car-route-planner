package com.mg4.routeplanner.obd

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ObdStateTest {

    @Before
    fun setUp() {
        ObdState.setConnected(false)
        ObdState.resetTripSoc()
        ObdState.resetTripDistance()
    }

    @After
    fun tearDown() {
        ObdState.setConnected(false)
        ObdState.resetTripSoc()
        ObdState.resetTripDistance()
    }

    @Test
    fun `moving ticks accumulate distance and moving seconds`() {
        ObdState.accumulateTrip(100.0, 3.0)
        assertEquals(100.0 * 3.0 / 3600.0, ObdState.tripKmDriven, 1e-9)
        assertEquals(3.0, ObdState.tripSeconds, 1e-9)
    }

    @Test
    fun `charge stops and pauses add no moving seconds`() {
        ObdState.accumulateTrip(100.0, 3.0)
        ObdState.accumulateTrip(0.0, 120.0) // parked / charging
        assertEquals(100.0 * 3.0 / 3600.0, ObdState.tripKmDriven, 1e-9)
        assertEquals(3.0, ObdState.tripSeconds, 1e-9)
    }

    @Test
    fun `crawling below the moving threshold counts distance but not time`() {
        ObdState.accumulateTrip(ObdState.MOVING_SPEED_KMH, 10.0)
        assertEquals(3.0 * 10.0 / 3600.0, ObdState.tripKmDriven, 1e-9)
        assertEquals(0.0, ObdState.tripSeconds, 1e-9)
    }

    @Test
    fun `average speed ignores idle time`() {
        // 6 s moving at 100 km/h, then 120 s parked
        repeat(2) { ObdState.accumulateTrip(100.0, 3.0) }
        ObdState.accumulateTrip(0.0, 120.0)
        assertEquals(100.0, ObdState.tripAvgSpeedKmh!!, 1e-9)
    }

    @Test
    fun `average speed stays null until there is enough moving data`() {
        ObdState.accumulateTrip(100.0, 3.0)
        assertNull(ObdState.tripAvgSpeedKmh)
    }

    @Test
    fun `reset clears all trip trackers`() {
        ObdState.accumulateTrip(100.0, 10.0)
        ObdState.resetTripDistance()
        assertEquals(0.0, ObdState.tripKmDriven, 1e-9)
        assertEquals(0.0, ObdState.tripSeconds, 1e-9)
        assertEquals(0.0, ObdState.tripAnchorKm, 1e-9)
        assertNull(ObdState.lastLiveFactor)
        assertNull(ObdState.tripAvgSpeedKmh)
    }

    // --- SoC history ---

    @Test
    fun `history keeps samples in order`() {
        ObdState.recordSocSample(1.0, 80.0)
        ObdState.recordSocSample(2.0, 79.5)
        ObdState.recordSocSample(3.0, 79.0)
        val h = ObdState.socHistorySnapshot()
        assertEquals(3, h.size)
        assertEquals(1.0, h.first().km, 1e-9)
        assertEquals(80.0, h.first().socPercent, 1e-9)
        assertEquals(79.0, h.last().socPercent, 1e-9)
    }

    @Test
    fun `history drops samples more than 60 km behind`() {
        ObdState.recordSocSample(0.0, 90.0)
        ObdState.recordSocSample(30.0, 85.0)
        ObdState.recordSocSample(61.0, 80.0)
        val h = ObdState.socHistorySnapshot()
        assertEquals(2, h.size)
        assertEquals(30.0, h.first().km, 1e-9)
    }

    @Test
    fun `resetting the trip SoC clears the history`() {
        ObdState.recordSocSample(1.0, 80.0)
        ObdState.resetTripSoc()
        assertTrue(ObdState.socHistorySnapshot().isEmpty())
    }

    @Test
    fun `disconnect clears the history`() {
        ObdState.setConnected(true, "ELM")
        ObdState.recordSocSample(1.0, 80.0)
        ObdState.setConnected(false)
        assertTrue(ObdState.socHistorySnapshot().isEmpty())
    }

    @Test
    fun `HV energy integrates while driving and resets with the trip`() {
        ObdState.accumulateHvEnergy(20.0, 1800.0) // 20 kW for 30 min = 10 kWh
        assertEquals(10.0, ObdState.tripHvEnergyKwh, 1e-9)
        ObdState.resetTripDistance()
        assertEquals(0.0, ObdState.tripHvEnergyKwh, 1e-9)
    }

    // --- live readings ---

    private fun setLive(soc: Double? = null, tempC: Double? = null, ageMs: Long = 0) {
        ObdState.update {
            it.copy(
                connected = true,
                deviceName = "ELM327",
                soc = soc,
                batteryTempC = tempC,
                lastUpdateMs = System.currentTimeMillis() - ageMs,
            )
        }
    }

    @Test
    fun `fresh live SoC is reported as a fraction`() {
        setLive(soc = 80.0)
        assertEquals(0.8, ObdState.liveSocFraction()!!, 1e-9)
    }

    @Test
    fun `stale and disconnected readings are ignored`() {
        setLive(soc = 80.0, ageMs = ObdState.LIVE_SOC_FRESH_MS + 1)
        assertNull(ObdState.liveSocFraction())
        ObdState.setConnected(false)
        setLive(soc = 80.0)
        ObdState.setConnected(false)
        assertNull(ObdState.liveSocFraction())
    }

    @Test
    fun `live SoC is not clamped to the physical range`() {
        setLive(soc = 120.0)
        assertEquals(1.2, ObdState.liveSocFraction()!!, 1e-9)
    }

    @Test
    fun `fresh pack temperature is reported and stale is ignored`() {
        setLive(tempC = 22.5)
        assertEquals(22.5, ObdState.livePackTempC()!!, 1e-9)
        setLive(tempC = 22.5, ageMs = ObdState.LIVE_SOC_FRESH_MS + 1)
        assertNull(ObdState.livePackTempC())
    }

    @Test
    fun `disconnect drops readings and device name`() {
        setLive(soc = 80.0)
        ObdState.setConnected(false)
        val r = ObdState.readings.value
        assertEquals(false, r.connected)
        assertNull(r.soc)
        assertEquals("", r.deviceName)
    }

    @Test
    fun `markTripStart records the anchor and the current SoC`() {
        setLive(soc = 80.0)
        ObdState.accumulateTrip(100.0, 36.0) // 1 km
        ObdState.markTripStart()
        assertEquals(100.0 * 36.0 / 3600.0, ObdState.tripAnchorKm, 1e-9)
        assertEquals(80.0, ObdState.tripStartSoc.value!!, 1e-9)
    }

    @Test
    fun `trip SoC drop is positive only`() {
        setLive(soc = 80.0)
        ObdState.markTripStart()
        setLive(soc = 75.0)
        assertEquals(0.05, ObdState.tripSocDropFraction()!!, 1e-9)
        setLive(soc = 85.0)
        assertNull(ObdState.tripSocDropFraction())
    }

    @Test
    fun `resetTripSoc clears the anchor and history`() {
        setLive(soc = 80.0)
        ObdState.markTripStart()
        ObdState.recordSocSample(1.0, 79.0)
        ObdState.resetTripSoc()
        assertNull(ObdState.tripStartSoc.value)
        assertTrue(ObdState.socHistorySnapshot().isEmpty())
    }

    @Test
    fun `average speed boundary is five seconds of moving time`() {
        ObdState.accumulateTrip(100.0, 5.0)
        assertNull(ObdState.tripAvgSpeedKmh)
        ObdState.accumulateTrip(100.0, 0.001)
        assertTrue(ObdState.tripAvgSpeedKmh != null)
    }
}
