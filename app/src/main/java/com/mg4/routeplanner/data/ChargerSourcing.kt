package com.mg4.routeplanner.data

import android.content.Context
import com.mg4.routeplanner.data.net.NetClient
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.route.ChargerFinder
import com.mg4.routeplanner.route.ChargerSourcingOutcome
import com.mg4.routeplanner.route.LocalChargerLookup
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.cos

/**
 * DB-first charger sourcing for the planner (KTD1, R1/R2/R12).
 *
 * [CachedChargerFinder] implements the existing [ChargerFinder] seam: it asks
 * the local charger store first (bounded bbox queries), applies R2
 * qualification, and only falls back to live OCM for areas the cache cannot
 * serve — at most [OCM_GAP_FILL_BUDGET] calls per plan. Gap-fill results are
 * merged into the store as ordinary charger rows (never coverage records or
 * tombstones), so a second plan over the same area spends no OCM budget.
 *
 * The composite is pure and JVM-testable; only [RoomChargerLookup] and
 * [ChargerSourcing] touch Android/Room.
 */

/** max live OCM calls one plan may spend on gap-fill (KTD1) */
const val OCM_GAP_FILL_BUDGET = 6

/** a lat/lon bounding box around a probe point */
internal data class ChargerQueryBox(val lat0: Double, val lat1: Double, val lon0: Double, val lon1: Double)

/** web-mercator-free bbox: degrees per km at the given latitude */
internal fun boundingBox(lat: Double, lon: Double, radiusKm: Double): ChargerQueryBox {
    val latPerKm = 1.0 / 111.32
    val lonPerKm = 1.0 / (111.32 * cos(Math.toRadians(lat)).coerceAtLeast(1e-6))
    return ChargerQueryBox(
        lat0 = lat - radiusKm * latPerKm,
        lat1 = lat + radiusKm * latPerKm,
        lon0 = lon - radiusKm * lonPerKm,
        lon1 = lon + radiusKm * lonPerKm,
    )
}

/** true when the connector text names a fast connector (CCS / CHAdeMO) */
internal fun isFastConnector(connector: String): Boolean = OcmClient.isFastConnector(connector)

/**
 * R2 qualification over stored/cached rows: minimum power, fast-connector text
 * when [fastOnly], radius around the probe, dedupe by charger id (first row
 * wins), operational rows ranked ahead of non-operational ones but never
 * dropped, then capped at [limit] (retained-candidate cap).
 */
internal fun qualifyChargers(
    chargers: List<OcmClient.Charger>,
    centerLat: Double,
    centerLon: Double,
    radiusKm: Double,
    minPowerKw: Double,
    fastOnly: Boolean,
    limit: Int = ChargerStore.RETAINED_CANDIDATE_CAP,
): List<OcmClient.Charger> {
    val byId = LinkedHashMap<Long, OcmClient.Charger>()
    val distanceById = HashMap<Long, Double>()
    for (c in chargers) {
        if (c.powerKw < minPowerKw) continue
        if (fastOnly && !isFastConnector(c.connector)) continue
        val distance = GeoTools.distanceKm(centerLat, centerLon, c.latitude, c.longitude)
        if (distance > radiusKm) continue
        if (byId.putIfAbsent(c.id, c) == null) distanceById[c.id] = distance
    }
    return byId.values
        .sortedWith(
            compareByDescending<OcmClient.Charger> { it.isOperational }
                .thenByDescending { it.powerKw }
                .thenBy { distanceById[it.id] ?: Double.MAX_VALUE }
        )
        .take(ChargerStore.retainedQueryLimit(limit))
}

/**
 * Composite charger source: local store first, live OCM gap-fill within the
 * per-plan budget (KTD1). Counters and the aggregate [sourcingOutcome] make
 * the behavior assertable from JVM tests and readable in the plan failure.
 */
class CachedChargerFinder(
    private val local: LocalChargerLookup,
    private val remote: ChargerFinder,
    private val merge: suspend (List<OcmClient.Charger>) -> Unit = {},
    private val budget: Int = OCM_GAP_FILL_BUDGET,
) : ChargerFinder {

    /** local lookups that served qualified candidates */
    var localHits = 0
        private set

    /** live OCM calls attempted (throwing calls count — they spend quota) */
    override var remoteCalls = 0
        private set

    private var sawCandidates = false
    private var sawOcmFailure = false
    private var sawEmptyArea = false
    private var sawUnqualifiedRows = false

    override val sourcingOutcome: ChargerSourcingOutcome
        get() = when {
            sawCandidates -> ChargerSourcingOutcome.OK
            sawOcmFailure -> ChargerSourcingOutcome.OCM_UNAVAILABLE
            sawEmptyArea -> ChargerSourcingOutcome.CACHE_EMPTY
            sawUnqualifiedRows -> ChargerSourcingOutcome.NO_CANDIDATES
            else -> ChargerSourcingOutcome.OK
        }

    override suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): OcmClient.NearbyResult {
        val boundedLimit = ChargerStore.retainedQueryLimit(limit)
        val rows = local.findNear(lat, lon, radiusKm, minPowerKw, boundedLimit, fastOnly)
        val cached = qualifyChargers(rows, lat, lon, radiusKm, minPowerKw, fastOnly, limit)
        if (cached.isNotEmpty()) {
            localHits++
            sawCandidates = true
            return OcmClient.NearbyResult(cached, cached.size)
        }
        if (rows.isNotEmpty()) sawUnqualifiedRows = true

        if (remoteCalls >= budget) {
            // budget spent: OCM was never consulted for this area, so do NOT
            // claim the area was empty — the generic reachability message is
            // more accurate than a false "OCM returned no chargers"
            return OcmClient.NearbyResult(emptyList(), 0)
        }
        remoteCalls++
        val result = try {
            remote.nearby(lat, lon, radiusKm, minPowerKw, limit, fastOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            sawOcmFailure = true
            return OcmClient.NearbyResult(emptyList(), 0)
        }
        if (result.chargers.isEmpty()) {
            if (rows.isEmpty()) sawEmptyArea = true
            return OcmClient.NearbyResult(emptyList(), 0)
        }
        sawCandidates = true
        try {
            merge(result.chargers)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // a cache write failure must not fail the plan: the chargers are in hand
        }
        return result
    }
}

/** Room-backed bounded local lookup; the only Android-coupled part of sourcing */
internal class RoomChargerLookup : LocalChargerLookup {
    override suspend fun findNear(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): List<OcmClient.Charger> {
        val box = boundingBox(lat, lon, radiusKm)
        return ChargerStore.chargerDao
            .inBoundsPowerOrdered(
                box.lat0, box.lat1, box.lon0, box.lon1,
                minPowerKw, fastOnly, ChargerStore.retainedQueryLimit(limit),
            )
            .map { it.toCharger() }
    }
}

/** planner-side wiring: owns lazy store/env initialization and the OCM key read */
object ChargerSourcing {

    @Volatile
    private var initialized = false

    /**
     * Lazy, idempotent, thread-safe. Planner paths (phone ViewModel, OBD
     * service re-plan) must never hit an uninitialized database or env store.
     */
    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            ChargerStore.init(context.applicationContext)
            EnvStore.init(context.applicationContext)
            initialized = true
        }
    }

    /** per-plan charger source: cache first, budgeted OCM gap-fill */
    fun create(context: Context, net: NetClient, budget: Int = OCM_GAP_FILL_BUDGET): ChargerFinder {
        ensureInitialized(context)
        return CachedChargerFinder(
            local = RoomChargerLookup(),
            remote = OcmClient(net, EnvStore.get(EnvStore.KEY_OCM_API_KEY)),
            merge = { ChargerStore.merge(it) },
            budget = budget,
        )
    }
}
