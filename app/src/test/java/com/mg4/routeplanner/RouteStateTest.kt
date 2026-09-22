package com.mg4.routeplanner

import com.mg4.routeplanner.data.VehicleRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class RouteStateTest {

    @Before
    fun setUp() = resetGlobals()

    @After
    fun tearDown() = resetGlobals()

    @Test
    fun `default vehicle id matches the registry default`() {
        assertEquals(VehicleRegistry.default.id, RouteState.vehicleId)
    }

    @Test
    fun `plan holds the assigned result until cleared`() {
        val plan = testPlan()
        RouteState.plan = plan
        assertEquals(plan, RouteState.plan)
        RouteState.plan = null
        assertNull(RouteState.plan)
    }

    @Test
    fun `navigating starts false and charging settings carry the documented defaults`() {
        assertFalse(RouteState.navigating)
        assertEquals(RouteState.DEFAULT_MAX_CHARGE_SOC, RouteState.maxChargeSoc, 1e-9)
        assertEquals(RouteState.DEFAULT_ARRIVAL_BUFFER_SOC, RouteState.arrivalBufferSoc, 1e-9)
        assertEquals(RouteState.DEFAULT_CHARGER_ARRIVAL_SOC, RouteState.chargerArrivalSoc, 1e-9)
    }
}
