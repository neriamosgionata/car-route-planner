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
        assertEquals(
            mild.chargePowerKw(0.5) * ConsumptionModel.CHARGE_DERATE_MIN,
            cold.chargePowerKw(0.5),
            1e-9,
        )
        // charge time scales inversely with the derate
        assertEquals(
            mild.chargeTimeMinutes(0.2, 0.8) / ConsumptionModel.CHARGE_DERATE_MIN,
            cold.chargeTimeMinutes(0.2, 0.8),
            1e-6,
        )
    }

    @Test
    fun `station power caps the charge window and slower stations take longer`() {
        val m = model()
        val slow = m.chargeTimeMinutes(0.2, 0.8, 50.0)
        val fast = m.chargeTimeMinutes(0.2, 0.8, 150.0)
        assertTrue("slow=$slow fast=$fast", slow > fast)
        // 50 kW x the delivery derate stays below the curve over 0.2..0.8,
        // so the whole window is station-limited: energy / effective power
        val expected = 0.6 * vehicle.batteryUsableKwh /
            (50.0 * ConsumptionModel.STATION_DELIVERY_FACTOR) * 60.0
        assertEquals(expected, slow, 1e-9)
    }

    @Test
    fun `station above the vehicle peak matches the vehicle-curve-only time`() {
        val m = model()
        val abovePeak = 2.0 * vehicle.maxDcPowerKw
        assertEquals(
            m.chargeTimeMinutes(0.2, 0.8),
            m.chargeTimeMinutes(0.2, 0.8, abovePeak),
            1e-12,
        )
    }

    @Test
    fun `station delivery derate applies to the station side`() {
        val m = model()
        // 100 kW station -> 90 kW effective, below the curve over 0.4..0.6
        val expected = 0.2 * vehicle.batteryUsableKwh /
            (100.0 * ConsumptionModel.STATION_DELIVERY_FACTOR) * 60.0
        assertEquals(expected, m.chargeTimeMinutes(0.4, 0.6, 100.0), 1e-9)
    }

    @Test
    fun `cold pack derates the station side too`() {
        val warm = model().apply { batteryTempOverrideC = 20.0 }
        val cold = model().apply { batteryTempOverrideC = 0.0 }
        assertEquals(
            warm.chargeTimeMinutes(0.4, 0.6, 100.0) / ConsumptionModel.CHARGE_DERATE_MIN,
            cold.chargeTimeMinutes(0.4, 0.6, 100.0),
            1e-9,
        )
    }

    @Test
    fun `null or non-positive station power keeps the vehicle-curve-only result`() {
        val m = model()
        val legacy = m.chargeTimeMinutes(0.2, 0.8)
        assertEquals(legacy, m.chargeTimeMinutes(0.2, 0.8, null), 1e-12)
        assertEquals(legacy, m.chargeTimeMinutes(0.2, 0.8, 0.0), 1e-12)
        assertEquals(legacy, m.chargeTimeMinutes(0.2, 0.8, -50.0), 1e-12)
    }

    @Test
    fun `pack temperature override equal to a cold ambient changes nothing`() {
        val ambient = model().energyKwh(100.0, 90.0, 0.0, 0.0, 0.0, 0.0)
        val override = model().apply { batteryTempOverrideC = 0.0 }
            .energyKwh(100.0, 90.0, 0.0, 0.0, 0.0, 0.0)
        assertEquals(ambient, override, 1e-12)
    }

    @Test
    fun `charge derate never boosts power above the curve`() {
        val hot = model().apply { batteryTempOverrideC = 40.0 }
        assertEquals(model().chargePowerKw(0.5), hot.chargePowerKw(0.5), 1e-9)
        val warm = model().apply { batteryTempOverrideC = 10.0 }
        assertEquals(model().chargePowerKw(0.5), warm.chargePowerKw(0.5), 1e-9)
    }

    @Test
    fun `zero speed with positive distance is clamped to a finite drain`() {
        // Deliberate pin change (U5/R6): the traction term divides by speed, so
        // the physics now clamps the speed to MIN_ENERGY_SPEED_KMH. A stopped or
        // crawling segment yields a large but FINITE energy (previously +Infinity).
        // Zero distance still short-circuits to 0.0.
        val m = model()
        val result = m.energyKwh(10.0, 0.0, 0.0, 0.0, 20.0, 0.0)
        assertTrue("energy=$result", result.isFinite())
        assertTrue("energy=$result", result > 0.0)
        assertEquals(
            "the clamp uses exactly MIN_ENERGY_SPEED_KMH",
            m.energyKwh(10.0, ConsumptionModel.MIN_ENERGY_SPEED_KMH, 0.0, 0.0, 20.0, 0.0),
            result,
            1e-12,
        )
        // nonsensical negative speeds clamp the same way
        assertEquals(result, m.energyKwh(10.0, -30.0, 0.0, 0.0, 20.0, 0.0), 1e-12)
        assertEquals(0.0, m.energyKwh(0.0, 0.0, 0.0, 0.0, 20.0, 0.0), 1e-12)
    }

    @Test
    fun `freezing ambient raises consumption above the 20 C reference`() {
        val mild = energy(model())
        val freezing = model().energyKwh(100.0, 90.0, 0.0, 0.0, -10.0, 0.0)
        assertTrue(freezing > mild)
    }

    @Test
    fun `accessory load follows the HVAC and battery-thermal branches`() {
        // tractionKw at standstill is the pure accessory load: baseAux + HVAC + battery thermal
        assertEquals(3.1, model().tractionKw(0.0, 5.0), 1e-9)   // HVAC full + heater full
        assertEquals(1.9, model().tractionKw(0.0, 12.0), 1e-9)  // HVAC 60% + heater half
        assertEquals(0.6, model().tractionKw(0.0, 20.0), 1e-9)  // comfort band
        assertEquals(1.9, model().tractionKw(0.0, 30.0), 1e-9)  // hot day: HVAC full, no heater
    }

    @Test
    fun `charge time handles degenerate and out-of-domain ranges`() {
        assertEquals(0.0, model().chargeTimeMinutes(0.0, 0.0), 1e-12)
        assertEquals(0.0, model().chargeTimeMinutes(0.8, 0.5), 1e-12)
        val full = model().chargeTimeMinutes(0.0, 1.0)
        assertTrue(full.isFinite())
        assertTrue(full > 0.0)
        // values above 1 are outside the defined domain but are not clamped: the flat tail keeps charging
        val over = model().chargeTimeMinutes(0.0, 1.2)
        assertTrue(over.isFinite())
        assertTrue(over > full)
    }

    @Test
    fun `charge power clamps outside the curve`() {
        assertEquals(130.0, model().chargePowerKw(0.0), 1e-9)
        assertEquals(130.0, model().chargePowerKw(0.05), 1e-9)
        assertEquals(15.0, model().chargePowerKw(1.0), 1e-9)
        assertEquals(15.0, model().chargePowerKw(1.4), 1e-9)
    }

    @Test
    fun `signed headwind raises energy and tailwind lowers it`() {
        val m = model()
        val calm = energy(m)
        val head = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 20.0)
        val tail = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, -20.0)
        assertTrue("head=$head calm=$calm", head > calm)
        assertTrue("tail=$tail calm=$calm", tail < calm)
        assertTrue("tail=$tail", tail > 0.0)
    }

    @Test
    fun `a tailwind faster than the car cannot push it`() {
        val m = model()
        val mild = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, -25.0)
        val absurd = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, -200.0)
        assertTrue("energy=$absurd", absurd.isFinite())
        assertTrue("absurd=$absurd mild=$mild", absurd < mild)
        // at zero longitudinal airspeed only the accessory load is left
        assertEquals(m.tractionKw(0.0, 20.0) / 90.0 * 100.0, absurd, 1e-9)
    }

    @Test
    fun `crosswind adds drag with no sign flip`() {
        val m = model()
        val calm = energy(m)
        val left = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 0.0, 25.0)
        val right = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 0.0, -25.0)
        assertTrue("left=$left calm=$calm", left > calm)
        assertEquals(left, right, 1e-12)
        // the lateral term is at least the side-drag force over the distance
        // (the raised effective airspeed of the traction term adds on top)
        val vLat = 25.0 / 3.6
        val crossDragKwh = 0.5 * 1.225 * vehicle.cdaM2 * vLat * vLat * 100_000.0 /
            vehicle.drivetrainEfficiency / 3.6e6
        assertTrue("left=$left lower-bound=${calm + crossDragKwh}", left > calm + crossDragKwh)
    }

    @Test
    fun `headwind and crosswind compound`() {
        val m = model()
        val head = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 20.0)
        val both = m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 20.0, 25.0)
        assertTrue("both=$both head=$head", both > head)
    }

    @Test
    fun `crosswind defaults to zero and keeps the legacy numbers`() {
        val m = model()
        assertEquals(
            m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 15.0),
            m.energyKwh(100.0, 90.0, 0.0, 0.0, 20.0, 15.0, 0.0),
            1e-12,
        )
    }

    @Test
    fun `flat-90 reference stays in the physical band and scales with the vehicle`() {
        val refs = VehicleRegistry.profiles.associate { it.id to modelFor(it).referenceKwhPer100km() }
        for ((id, ref) in refs) {
            assertTrue("$id reference out of band: $ref", ref in 11.0..17.0)
        }
        assertTrue(refs.getValue("mg4-xpower") > refs.getValue("mg4-64"))
        assertTrue(refs.getValue("mg4-64") > refs.getValue("mg4-51"))
    }

    private fun modelFor(v: com.mg4.routeplanner.data.VehicleProfile) =
        ConsumptionModel(v, FakeCalibration())
}
