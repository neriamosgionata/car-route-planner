package com.mg4.routeplanner.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.mg4.routeplanner.data.net.NetClient
import com.mg4.routeplanner.data.net.OcmClient

/**
 * Bulk "cache all of Europe" downloader.
 *
 * Strategy: coarse grid over Europe; a fetch that returns the full 500-result
 * cap is TRUNCATED (its real reach is smaller than the radius), so the point
 * subdivides into 4 children with half the radius — the classic quadtree.
 * Sparse areas return < 500 and stop immediately (exhaustive).
 *
 * Resumable by design: every successful fetch writes a [CoverageEntity]
 * (7-day freshness), and jobs whose point is already covered are skipped — a
 * paused/cancelled run continues where it left off, including across days
 * (OCM free keys have a daily request budget; [DAILY_BUDGET] stops the run
 * with a message, progress is kept).
 */
object ChargerBulkCache {

    data class Status(
        val running: Boolean = false,
        val done: Int = 0,
        val queued: Int = 0,
        val chargersAdded: Int = 0,
        val requestsThisRun: Int = 0,
        val message: String = "",
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private const val EUROPE_MIN_LAT = 35.0
    private const val EUROPE_MAX_LAT = 72.5
    private const val EUROPE_MIN_LON = -11.0
    private const val EUROPE_MAX_LON = 32.0
    private const val START_RADIUS_KM = 150.0
    private const val START_SPACING_KM = 240.0
    private const val MIN_RADIUS_KM = 3.0
    private const val LIMIT = 2000
    private const val CONCURRENCY = 3
    private const val DAILY_BUDGET = 900
    private const val MAX_PROCESSED_JOBS = 20000

    @Volatile
    private var cancelRequested = false

    private var scope: CoroutineScope? = null

    fun start() {
        if (_status.value.running) return
        cancelRequested = false
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        s.launch { run() }
    }

    fun cancel() {
        cancelRequested = true
    }

    private suspend fun CoroutineScope.run() {
        val ocmKey = EnvStore.get(EnvStore.KEY_OCM_API_KEY)
        if (ocmKey.isBlank()) {
            _status.value = Status(message = "OCM API key missing — set it above first.")
            return
        }
        _status.value = Status(running = true, message = "Starting…")
        val ocm = OcmClient(NetClient(), ocmKey)
        val dao = ChargerStore.chargerDao
        val coverageDao = ChargerStore.coverageDao
        // wipe stale coverage claims (older rows overclaim truncated fetches)
        coverageDao.clear()

        val latPerKm = 1.0 / 111.32
        val lonPerKm = 1.0 / (111.32 * 0.65)

        // coarse seed grid covering Europe
        val jobs = ArrayDeque<Triple<Double, Double, Double>>()
        var lat = EUROPE_MIN_LAT
        while (lat <= EUROPE_MAX_LAT) {
            var lon = EUROPE_MIN_LON
            while (lon <= EUROPE_MAX_LON) {
                jobs.addLast(Triple(lat, lon, START_RADIUS_KM))
                lon += START_SPACING_KM * lonPerKm
            }
            lat += START_SPACING_KM * latPerKm
        }

        var done = 0
        var added = 0
        var requests = 0

        while (jobs.isNotEmpty() && !cancelRequested && requests < DAILY_BUDGET && done < MAX_PROCESSED_JOBS) {
            val freshSince = System.currentTimeMillis() - ChargerStore.COVERAGE_FRESHNESS_MS
            val freshCoverage = coverageDao.coverageSince(freshSince)

            val batch = mutableListOf<Triple<Double, Double, Double>>()
            while (batch.size < CONCURRENCY && jobs.isNotEmpty()) batch.add(jobs.removeFirst())

            val results = batch.map { (lat, lon, r) ->
                async {
                    // resume/overlap skip: already-covered points cost nothing
                    val covered = freshCoverage.any { cov ->
                        GeoTools.distanceKm(lat, lon, cov.centerLat, cov.centerLon) <= cov.radiusKm
                    }
                    if (covered) {
                        Triple(lat, lon, r) to null
                    } else {
                        Triple(lat, lon, r) to try {
                            ocm.nearby(lat, lon, r, minPowerKw = 0.0, limit = LIMIT, fastOnly = false)
                        } catch (e: Exception) {
                            android.util.Log.w("BulkCache", "fetch failed at ($lat,$lon): ${e.message}")
                            null
                        }
                    }
                }
            }.awaitAll()

            val now = System.currentTimeMillis()
            for ((pt, res) in results) {
                done++
                if (res == null) continue
                requests++
                val list = res.chargers
                val rawCount = res.rawCount
                val newCount = ChargerStore.merge(list)
                added += newCount
                // coverage radius: exhaustive fetches enumerated the WHOLE
                // requested circle; truncated ones only as far as their results
                // actually reached
                val reach = if (rawCount < LIMIT) {
                    pt.third
                } else {
                    (list.maxOfOrNull {
                        GeoTools.distanceKm(pt.first, pt.second, it.latitude, it.longitude)
                    } ?: 0.0).coerceIn(1.0, pt.third)
                }
                coverageDao.insert(
                    CoverageEntity(
                        centerLat = pt.first,
                        centerLon = pt.second,
                        radiusKm = reach,
                        fetchedAt = now,
                        resultCount = rawCount,
                        exhaustive = rawCount < LIMIT,
                    )
                )
                // truncated by the cap: subdivide into the unknown ring.
                // The test uses the RAW API count — the post-filter count is
                // lower (POIs without power ratings dropped) and would wrongly
                // mark dense cities as exhaustive, leaving inter-seed holes
                // (London sat in one: zero chargers cached!)
                if (rawCount >= LIMIT && pt.third > MIN_RADIUS_KM) {
                    val sub = pt.third / 2
                    // children probe BEYOND the enumerated zone: at 0.8×radius,
                    // but never inside the parent's actual reach (a child at
                    // 0.8R with reach 0.9R would be coverage-skipped and the
                    // ring would stay unexplored — the drill died one level
                    // early around London because of exactly this)
                    val off = maxOf(pt.third * 0.8, reach * 1.15)
                    val latOff = off * latPerKm
                    val lonOff = off * lonPerKm
                    jobs.addLast(Triple(pt.first - latOff, pt.second - lonOff, sub))
                    jobs.addLast(Triple(pt.first - latOff, pt.second + lonOff, sub))
                    jobs.addLast(Triple(pt.first + latOff, pt.second - lonOff, sub))
                    jobs.addLast(Triple(pt.first + latOff, pt.second + lonOff, sub))
                }
            }
            _status.value = Status(
                running = true,
                done = done,
                queued = jobs.size,
                chargersAdded = added,
                requestsThisRun = requests,
                message = "Caching…",
            )
            delay(30)
        }

        val msg = when {
            cancelRequested -> "Cancelled after $requests requests — progress is saved, resume anytime."
            requests >= DAILY_BUDGET -> "Daily API budget reached ($requests requests). Resume tomorrow — progress is saved."
            else -> "Done: $added chargers cached ($requests requests)."
        }
        _status.value = Status(
            running = false,
            done = done,
            queued = jobs.size,
            chargersAdded = added,
            requestsThisRun = requests,
            message = msg,
        )
        scope?.cancel()
        scope = null
    }
}
