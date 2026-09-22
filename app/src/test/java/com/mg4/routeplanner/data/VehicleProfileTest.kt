package com.mg4.routeplanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleProfileTest {

    @Test
    fun `registry ids are unique and byId falls back to the default`() {
        val ids = VehicleRegistry.profiles.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(VehicleRegistry.default, VehicleRegistry.byId("does-not-exist"))
        assertEquals("mg4-64", VehicleRegistry.byId("mg4-64").id)
    }

    @Test
    fun `every profile keeps usable below gross capacity`() {
        for (p in VehicleRegistry.profiles) {
            assertTrue("${p.id}: usable must be below gross", p.batteryUsableKwh < p.batteryGrossKwh)
            assertTrue("${p.id}: usable must be positive", p.batteryUsableKwh > 0.0)
        }
    }

    @Test
    fun `every profile keeps the SoC thresholds ordered`() {
        for (p in VehicleRegistry.profiles) {
            assertTrue(
                "${p.id}: arrival buffer must not exceed the charge threshold",
                p.arrivalBufferSoc <= p.chargeThresholdSoc,
            )
            assertTrue(
                "${p.id}: charge threshold must stay below the max charge",
                p.chargeThresholdSoc < p.maxChargeSoc,
            )
            assertTrue("${p.id}: max charge must stay at or below 1", p.maxChargeSoc <= 1.0)
        }
    }

    @Test
    fun `every charge curve has ordered SoC keys inside the unit interval`() {
        for (p in VehicleRegistry.profiles) {
            val keys = p.chargeCurve.map { it.first }
            assertEquals("${p.id}: SoC keys must be strictly increasing", keys.sorted(), keys)
            assertTrue("${p.id}: SoC keys must be within [0,1]", keys.all { it in 0.0..1.0 })
        }
    }

    @Test
    fun `every charge curve stays within the DC power cap and tapers after the first segment`() {
        for (p in VehicleRegistry.profiles) {
            val powers = p.chargeCurve.map { it.second }
            assertTrue("${p.id}: powers must be positive", powers.all { it > 0.0 })
            assertTrue("${p.id}: powers must not exceed maxDcPowerKw", powers.all { it <= p.maxDcPowerKw })
            // the first segment can rise into the peak; from the second point on the curve tapers
            val tail = powers.drop(1)
            assertEquals("${p.id}: curve must not rise after the first segment", tail.sortedDescending(), tail)
        }
    }

    @Test
    fun `XPower is heavier than the 64 kWh model`() {
        assertTrue(
            VehicleRegistry.byId("mg4-xpower").massKg > VehicleRegistry.byId("mg4-64").massKg,
        )
    }

    @Test
    fun `displayName joins brand model and trim`() {
        assertEquals("MG MG4 XPower (AWD)", VehicleRegistry.byId("mg4-xpower").displayName)
    }
}
