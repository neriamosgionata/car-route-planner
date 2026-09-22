package com.mg4.routeplanner.data

import com.mg4.routeplanner.testCharger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import com.mg4.routeplanner.data.net.OcmClient

class ChargerStoreTest {

    private fun entity(
        id: Long = 1L,
        name: String = "Test charger",
        lat: Double = 47.0,
        lon: Double = 8.0,
        powerKw: Double = 150.0,
        connector: String = "CCS",
        operational: Boolean = true,
        hash: Int = 0,
    ) = ChargerEntity(
        id = id,
        name = name,
        latitude = lat,
        longitude = lon,
        powerKw = powerKw,
        connector = connector,
        isOperational = operational,
        dataHash = hash,
        firstSeen = 100L,
        lastSeen = 200L,
        refreshCount = 3,
    )

    @Test
    fun `dataHash is stable for equal field sets`() {
        val a = testCharger()
        val b = testCharger()
        assertEquals(ChargerStore.dataHash(a), ChargerStore.dataHash(b))
    }

    @Test
    fun `dataHash ignores the charger id`() {
        assertEquals(
            ChargerStore.dataHash(testCharger(id = 1L)),
            ChargerStore.dataHash(testCharger(id = 999L)),
        )
    }

    @Test
    fun `dataHash changes when any mapped field changes`() {
        val base = ChargerStore.dataHash(testCharger())
        val variants = listOf(
            testCharger(name = "Other"),
            testCharger(latitude = 48.0),
            testCharger(longitude = 9.0),
            testCharger(powerKw = 22.0),
            testCharger(connector = "Type 2"),
            testCharger(isOperational = false),
        )
        for (v in variants) {
            assertNotEquals("variant must differ: $v", base, ChargerStore.dataHash(v))
        }
    }

    @Test
    fun `dataHash distinguishes raw-bit variants of zero`() {
        assertNotEquals(
            ChargerStore.dataHash(testCharger(latitude = 0.0)),
            ChargerStore.dataHash(testCharger(latitude = -0.0)),
        )
    }

    @Test
    fun `retained query limit is always bounded by the retained-candidate cap`() {
        assertEquals(
            ChargerStore.RETAINED_CANDIDATE_CAP,
            ChargerStore.retainedQueryLimit(Int.MAX_VALUE),
        )
        assertEquals(
            ChargerStore.RETAINED_CANDIDATE_CAP,
            ChargerStore.retainedQueryLimit(ChargerStore.RETAINED_CANDIDATE_CAP + 1),
        )
        assertEquals(10, ChargerStore.retainedQueryLimit(10))
        assertEquals(1, ChargerStore.retainedQueryLimit(0))
        assertEquals(1, ChargerStore.retainedQueryLimit(-5))
    }

    @Test
    fun `entity round-trips all mapped charger fields`() {
        val original = testCharger(
            id = 42L,
            name = "Ionity",
            latitude = 47.05,
            longitude = 8.31,
            powerKw = 350.0,
            isOperational = false,
            connector = "CCS (Type 2)",
        )
        val restored: OcmClient.Charger = entity(
            id = original.id,
            name = original.name,
            lat = original.latitude,
            lon = original.longitude,
            powerKw = original.powerKw,
            connector = original.connector,
            operational = original.isOperational,
        ).toCharger()
        assertEquals(original, restored)
    }
}
