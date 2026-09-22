package com.mg4.routeplanner.data

import com.mg4.routeplanner.FakeCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsumptionModelTest {

    private val vehicle = VehicleRegistry.byId("mg4-64")

    private fun model(bias: Double = 1.0, typical: Double? = null) =
        ConsumptionModel(vehicle, FakeCalibration(bias, typical))

    private fun energy(m: ConsumptionModel, distanceKm: Double = 100.0, speed: Double = 90.0) =
        m.energyKwh(distanceKm, speed, 0.0, 0.0, 20.0, 0.0)

    @Test
    fun `neutral calibration matches the raw physics`() {
        assertEquals(energy(model()), energy(model(bias = 1.0)), 1e-12)
        assertEquals(energy(model()) * 1.5, energy(model(bias = 1.5)), 1e-9)
    }

    @Test
    fun `learned bias and live factor are capped when combined`() {
        val raw = energy(model())
        // 1.5 x 1.6 would compound to 2.4 without the combined cap
        val high = model(bias = 1.5)
        high.biasOverride = 1.6
        assertEquals(raw * 1.6, energy(high), 1e-9)
        // 0.5 x 0.5 would compound to 0.25
        val low = model(bias = 0.5)
        low.biasOverride = 0.5
        assertEquals(raw * 0.6, energy(low), 1e-9)
    }

    @Test
    fun `typical consumption target scales the model`() {
        val ref = model().referenceKwhPer100km()
        val scaled = model(typical = ref * 1.2)
        assertEquals(energy(model()) * 1.2, energy(scaled), 1e-6)
    }

    @Test
    fun `typical target is clamped to the physical envelope`() {
        val ref = model().referenceKwhPer100km()
        val high = model(typical = ref * 5.0)
        assertEquals(energy(model()) * 1.6, energy(high), 1e-6)
        val low = model(typical = ref * 0.1)
        assertEquals(energy(model()) * 0.6, energy(low), 1e-6)
    }

    @Test
    fun `pack temperature override equal to ambient changes nothing`() {
        val m = model()
        val withOverride = model().apply { batteryTempOverrideC = 20.0 }
        assertEquals(energy(m), energy(withOverride), 1e-9)
    }

    @Test
    fun `warm pack lowers consumption in freezing weather`() {
        // neutral flat-90 energy at 20 C = vehicle part + 0.6 kW accessory
        val ref = model().referenceKwhPer100km()
        val vehiclePart = ref - 0.6 * (100.0 / 90.0)
        val coldAmbient = model().energyKwh(100.0, 90.0, 0.0, 0.0, 0.0, 0.0)
        val warmPack = model().apply { batteryTempOverrideC = 20.0 }
            .energyKwh(100.0, 90.0, 0.0, 0.0, 0.0, 0.0)
        assertTrue(warmPack < coldAmbient)
        // ambient still 0 C (HVAC 1.5 kW), pack warm: no heater, no derate
        val expected = vehiclePart + 1.9 * (100.0 / 90.0)
        assertEquals(expected, warmPack, 1e-6)
    }

    @Test
    fun `cold pack raises consumption even in mild weather`() {
        val ref = model().referenceKwhPer100km()
        val vehiclePart = ref - 0.6 * (100.0 / 90.0)
        val mild = energy(model())
        val coldPack = model().apply { batteryTempOverrideC = 0.0 }.let { energy(it) }
        assertTrue(coldPack > mild)
        // ambient still 20 C (HVAC 0.2 kW), pack at 0 C: heater 1.2 kW + 1.075 derate
        val expected = (vehiclePart + 1.8 * (100.0 / 90.0)) * 1.075
        assertEquals(expected, coldPack, 1e-6)
    }

    @Test
    fun `cold pack derates DC charge power`() {
        val mild = model()
        val warm = model().apply { batteryTempOverrideC = 20.0 }
        val cold = model().apply { batteryTempOverrideC = 0.0 }
        assertEquals(mild.chargePowerKw(0.5), warm.chargePowerKw(0.5), 1e-9)
        assertEquals(mild.chargePowerKw(0.5) * 0.55, cold.chargePowerKw(0.5), 1e-9)
        // charge time scales inversely with the derate
        assertEquals(
            mild.chargeTimeMinutes(0.2, 0.8) / 0.55,
            cold.chargeTimeMinutes(0.2, 0.8),
            1e-6,
        )
    }

    @Test
    fun `charge derate never boosts power above the curve`() {
        val hot = model().apply { batteryTempOverrideC = 40.0 }
        assertEquals(model().chargePowerKw(0.5), hot.chargePowerKw(0.5), 1e-9)
        val warm = model().apply { batteryTempOverrideC = 10.0 }
        assertEquals(model().chargePowerKw(0.5), warm.chargePowerKw(0.5), 1e-9)
    }
}
