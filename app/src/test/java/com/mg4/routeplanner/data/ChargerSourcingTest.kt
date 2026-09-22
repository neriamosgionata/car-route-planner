package com.mg4.routeplanner.data

import com.mg4.routeplanner.FakeChargerFinder
import com.mg4.routeplanner.FakeLocalChargerLookup
import com.mg4.routeplanner.route.ChargerSourcingOutcome
import com.mg4.routeplanner.route.LocalChargerLookup
import com.mg4.routeplanner.testCharger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class ChargerSourcingTest {

    private fun finder(
        local: LocalChargerLookup,
        remote: FakeChargerFinder = FakeChargerFinder(emptyList()),
        merge: suspend (List<com.mg4.routeplanner.data.net.OcmClient.Charger>) -> Unit = {},
        budget: Int = OCM_GAP_FILL_BUDGET,
    ) = CachedChargerFinder(local = local, remote = remote, merge = merge, budget = budget)

    @Test
    fun `cache hit returns qualified local chargers with zero remote calls`() = runTest {
        val local = FakeLocalChargerLookup(listOf(testCharger(id = 1, powerKw = 150.0, connector = "CCS")))
        val remote = FakeChargerFinder(listOf(testCharger(id = 9)))
        val source = finder(local, remote)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(1L), result.chargers.map { it.id })
        assertEquals(0, remote.calls)
        assertEquals(0, source.remoteCalls)
        assertEquals(1, source.localHits)
        assertEquals(ChargerSourcingOutcome.OK, source.sourcingOutcome)
    }

    @Test
    fun `cache miss falls back to OCM within the per-plan budget and stops at it`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(listOf(testCharger(id = 1)))
        val source = finder(local, remote, budget = 3)

        repeat(5) { i ->
            source.nearby(47.0 + i * 0.1, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)
        }

        assertEquals(3, remote.calls)
        assertEquals(3, source.remoteCalls)
    }

    @Test
    fun `below-threshold power and non-fast stored connectors are excluded`() = runTest {
        val local = FakeLocalChargerLookup(
            listOf(
                testCharger(id = 1, powerKw = 22.0, connector = "CCS"),
                testCharger(id = 2, powerKw = 150.0, connector = "Type 2"),
                testCharger(id = 3, powerKw = 150.0, connector = "CCS"),
            )
        )
        val remote = FakeChargerFinder(listOf(testCharger(id = 9)))
        val source = finder(local, remote)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(3L), result.chargers.map { it.id })
        // a qualifying row is a cache hit: no gap-fill
        assertEquals(0, remote.calls)
    }

    @Test
    fun `non-operational rows rank below operational ones but stay candidates`() = runTest {
        val local = FakeLocalChargerLookup(
            listOf(
                testCharger(id = 1, powerKw = 350.0, isOperational = false),
                testCharger(id = 2, powerKw = 150.0, isOperational = true),
            )
        )
        val source = finder(local)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(2L, 1L), result.chargers.map { it.id })
    }

    @Test
    fun `gap-fill merges into the cache so a second plan makes zero remote calls`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(listOf(testCharger(id = 7, powerKw = 150.0)))
        val first = finder(local, remote, merge = { local.merge(it) })

        val firstResult = first.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(7L), firstResult.chargers.map { it.id })
        assertEquals(1, remote.calls)
        assertEquals(listOf(7L), local.stored.map { it.id })

        val second = finder(local, remote, merge = { local.merge(it) })
        val secondResult = second.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(7L), secondResult.chargers.map { it.id })
        assertEquals(1, remote.calls)
        assertEquals(0, second.remoteCalls)
        assertEquals(1, second.localHits)
    }

    @Test
    fun `dense area result is capped and power-ordered`() = runTest {
        val dense = (1..1000).map { i ->
            testCharger(id = i.toLong(), powerKw = i.toDouble(), connector = "CCS")
        }
        val local = FakeLocalChargerLookup(dense)
        val source = finder(local)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 0.0, limit = 10_000, fastOnly = false)

        assertEquals(ChargerStore.RETAINED_CANDIDATE_CAP, result.chargers.size)
        assertEquals(1000.0, result.chargers.first().powerKw, 0.0)
        // the local query itself must be bounded to the retained-candidate cap
        assertEquals(ChargerStore.RETAINED_CANDIDATE_CAP, local.lastLimit)
    }

    @Test
    fun `remote failure on a cache miss degrades to empty and reports OCM unavailable`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("Open Charge Map API key missing.")
        }
        val source = finder(local, remote)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertTrue(result.chargers.isEmpty())
        assertEquals(1, remote.calls)
        assertEquals(1, source.remoteCalls)
        assertEquals(ChargerSourcingOutcome.OCM_UNAVAILABLE, source.sourcingOutcome)
    }

    @Test
    fun `cached candidates survive a remote failure on another area`() = runTest {
        val local = object : LocalChargerLookup {
            var calls = 0
            override suspend fun findNear(
                lat: Double,
                lon: Double,
                radiusKm: Double,
                minPowerKw: Double,
                limit: Int,
                fastOnly: Boolean,
            ): List<com.mg4.routeplanner.data.net.OcmClient.Charger> =
                if (++calls == 1) listOf(testCharger(id = 1)) else emptyList()
        }
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("HTTP 429")
        }
        val source = finder(local, remote)

        val hit = source.nearby(47.0, 8.0, radiusKm = 5.0, minPowerKw = 50.0, limit = 100, fastOnly = true)
        val miss = source.nearby(47.1, 8.0, radiusKm = 5.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertEquals(listOf(1L), hit.chargers.map { it.id })
        assertTrue(miss.chargers.isEmpty())
        // candidates were found somewhere: the plan is not a sourcing failure
        assertEquals(ChargerSourcingOutcome.OK, source.sourcingOutcome)
    }

    @Test
    fun `empty cache and empty remote report CACHE_EMPTY`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(emptyList())
        val source = finder(local, remote)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertTrue(result.chargers.isEmpty())
        assertEquals(ChargerSourcingOutcome.CACHE_EMPTY, source.sourcingOutcome)
    }

    @Test
    fun `rows that fail qualification are reported as no candidates`() = runTest {
        val local = FakeLocalChargerLookup(listOf(testCharger(id = 1, powerKw = 22.0, connector = "CCS")))
        val remote = FakeChargerFinder(emptyList())
        val source = finder(local, remote)

        val result = source.nearby(47.0, 8.0, radiusKm = 10.0, minPowerKw = 50.0, limit = 100, fastOnly = true)

        assertTrue(result.chargers.isEmpty())
        // the area kept looking remotely (local rows existed but none qualified)
        assertEquals(1, source.remoteCalls)
        assertEquals(ChargerSourcingOutcome.NO_CANDIDATES, source.sourcingOutcome)
    }

    @Test
    fun `qualification helper applies power and connector filters, radius, order and id dedupe`() {
        val rows = listOf(
            testCharger(id = 1, powerKw = 150.0, connector = "CCS"),
            testCharger(id = 1, powerKw = 50.0, connector = "CCS"),
            testCharger(id = 2, powerKw = 22.0, connector = "CCS"),
            testCharger(id = 3, powerKw = 150.0, connector = "Type 2"),
            testCharger(id = 4, powerKw = 350.0, connector = "CHAdeMO", isOperational = false),
            testCharger(id = 5, powerKw = 100.0, connector = "CCS", latitude = 48.0),
        )

        val out = qualifyChargers(
            rows, centerLat = 47.0, centerLon = 8.0, radiusKm = 10.0,
            minPowerKw = 50.0, fastOnly = true, limit = 10,
        )

        assertEquals(listOf(1L, 4L), out.map { it.id })
        assertEquals(150.0, out.first().powerKw, 0.0)
    }

    @Test
    fun `mixed-connector cached AC row is excluded even where live OCM would keep it`() {
        // the map-grade cache stores only the best connector: here the operational
        // 22 kW AC one, while the live 150 kW CCS connector is non-operational.
        // Live OCM (fastOnly, min 50 kW) would return the POI; the cache path
        // drops it. Accepted divergence pinned by R2.
        val cached = testCharger(id = 1, powerKw = 22.0, connector = "Type 2", isOperational = true)

        val out = qualifyChargers(
            listOf(cached), centerLat = 47.0, centerLon = 8.0, radiusKm = 10.0,
            minPowerKw = 50.0, fastOnly = true,
        )

        assertTrue(out.isEmpty())
    }

    @Test
    fun `bounding box brackets the query radius`() {
        val box = boundingBox(47.0, 8.0, 20.0)

        assertEquals(20.0 / 111.32, box.lat1 - 47.0, 1e-9)
        assertEquals(20.0 / 111.32, 47.0 - box.lat0, 1e-9)
        assertEquals(20.0 / (111.32 * cos(Math.toRadians(47.0))), box.lon1 - 8.0, 1e-9)
        assertTrue("longitude span must exceed latitude span", box.lon1 - 8.0 > box.lat1 - 47.0)
    }
}
