package com.mg4.routeplanner.data.net

import com.mg4.routeplanner.route.MatrixFetcher
import com.mg4.routeplanner.route.OsrmMatrix
import com.mg4.routeplanner.route.RoadMode
import com.mg4.routeplanner.route.RoadModeSupport
import com.mg4.routeplanner.route.RouteFetcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** OSRM answered with a routing-level code (NoRoute/NoSegment) rather than a transport failure. */
class OsrmRoutingException(val code: String) : IllegalStateException("OSRM $code") {
    /** true for failures attributable to the requested road mode (KTD6 fallback trigger) */
    val isModeFailure: Boolean get() = code == "NoRoute" || code == "NoSegment"
}

/**
 * OSRM routing (public demo server by default; FOSSGIS policy: 1 req/s).
 * Base URL is configurable via env var OSRM_BASE_URL (self-hosted engines).
 * Every request acquires the shared [RateLimiter] (demo policy: 1 req/s).
 */
class OsrmClient(
    private val net: NetClient,
    baseUrl: String = com.mg4.routeplanner.data.EnvStore.get(
        com.mg4.routeplanner.data.EnvStore.KEY_OSRM_BASE_URL
    ),
    private val limiter: RateLimiter = RateLimiter.shared,
) : RouteFetcher, MatrixFetcher, RoadModeSupport {
    /** the limiter this client actually paces through (test-visible wiring pin) */
    internal val rateLimiter: RateLimiter get() = limiter
    private val base = baseUrl.trimEnd('/')

    override suspend fun route(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        mode: RoadMode,
    ): OsrmRoute {
        val url = "$base/route/v1/${mode.profile}/" +
            "$startLon,$startLat;$endLon,$endLat" +
            "?overview=full&geometries=polyline6&steps=true&annotations=false" +
            (mode.exclude?.let { "&exclude=$it" } ?: "")
        limiter.acquire()
        val resp = try {
            net.getJson(url, OsrmResponse.serializer())
        } catch (e: NetClient.HttpStatusException) {
            throw routingExceptionForBody(e.body) ?: e
        }
        if (resp.code == "Ok" && resp.routes.isNotEmpty()) {
            return resp.routes.first()
        }
        throw routingException(resp.code, resp.message.orEmpty()) ?:
            IllegalStateException("OSRM error: ${resp.code} ${resp.message.orEmpty()}")
    }

    private fun routingException(code: String, message: String = ""): OsrmRoutingException? =
        OsrmRoutingException(code).takeIf { it.isModeFailure }

    private fun routingExceptionForBody(body: String): OsrmRoutingException? {
        val code = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(body)
                .let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("code")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        }.getOrNull() ?: return null
        return routingException(code)
    }

    /**
     * One matrix call over `sources + destinations`; rows are sources, columns
     * are destinations. The coordinate cap is enforced before any network call.
     */
    override suspend fun table(
        sources: List<Pair<Double, Double>>,
        destinations: List<Pair<Double, Double>>,
        mode: RoadMode,
    ): OsrmMatrix {
        require(sources.isNotEmpty() && destinations.isNotEmpty()) {
            "OSRM table needs at least one source and one destination"
        }
        require(sources.size + destinations.size <= MatrixFetcher.MAX_COORDINATES) {
            "OSRM table supports at most ${MatrixFetcher.MAX_COORDINATES} coordinates, " +
                "got ${sources.size + destinations.size}"
        }
        val coords = (sources + destinations).joinToString(";") { (lat, lon) ->
            String.format(Locale.US, "%.6f,%.6f", lon, lat)
        }
        val sourceIds = sources.indices.joinToString(";")
        val destinationIds = destinations.indices.joinToString(";") { (it + sources.size).toString() }
        val url = "$base/table/v1/${mode.profile}/$coords?annotations=distance,duration" +
            "&sources=$sourceIds&destinations=$destinationIds" +
            (mode.exclude?.let { "&exclude=$it" } ?: "")
        limiter.acquire()
        val resp = net.getJson(url, OsrmTableResponse.serializer())
        if (resp.code != "Ok") {
            throw IllegalStateException("OSRM table error: ${resp.code} ${resp.message.orEmpty()}")
        }
        if (resp.durations.size != sources.size) {
            throw IllegalStateException(
                "OSRM table shape mismatch: ${resp.durations.size} row(s) for ${sources.size} source(s)",
            )
        }
        return OsrmMatrix(durationsSec = resp.durations, distancesM = resp.distances)
    }

    override suspend fun supportedModes(): Set<RoadMode> {
        supportCache[base]?.let { return it }
        val supported = try {
            limiter.acquire()
            val resp = net.getJson("$base/profiles", OsrmProfilesResponse.serializer())
            parseProfiles(resp)
        } catch (_: Exception) {
            // no gateway, malformed body, timeout: the stock backend serves Both only
            setOf(RoadMode.BOTH)
        }
        supportCache[base] = supported
        return supported
    }

    companion object {
        private val supportCache = ConcurrentHashMap<String, Set<RoadMode>>()

        internal fun parseProfiles(resp: OsrmProfilesResponse): Set<RoadMode> {
            val out = mutableSetOf(RoadMode.BOTH)
            val car = resp.profiles["car"]
            if (car != null && "motorway" in car.exclude) out += RoadMode.NORMAL
            if ("highway" in resp.profiles) out += RoadMode.HIGHWAY
            return out
        }
    }
}

/** shared Open-Meteo host for the elevation and weather clients */
private const val OPEN_METEO_BASE_URL = "https://api.open-meteo.com"

/**
 * Open-Meteo elevation (free, no key).
 */
class ElevationClient(
    private val net: NetClient,
    baseUrl: String = OPEN_METEO_BASE_URL,
) : com.mg4.routeplanner.route.ElevationFetcher {

    private val base = baseUrl.trimEnd('/')

    /** number of 429/5xx retries with backoff before giving up */
    private val maxRetries = 2

    override suspend fun elevations(points: List<Pair<Double, Double>>): List<Double> {
        val chunks = points.chunked(100)
        if (chunks.isEmpty()) return emptyList()
        // Chunks are independent requests; fetching them serially makes long
        // routes pay one round-trip per 100 points. Keep the same chunk count,
        // URLs, retry policy and result order, but bound concurrency so the
        // shared Open-Meteo host is not flooded.
        val results = coroutineScope {
            chunks.mapIndexed { index, chunk ->
                async { index to fetchChunk(chunk) }
            }.awaitAll()
        }
        return results.sortedBy { it.first }.flatMap { it.second }
    }

    private suspend fun fetchChunk(chunk: List<Pair<Double, Double>>): List<Double> {
        var attempt = 0
        while (true) {
            try {
                return chunksInFlight.withPermit { requestChunk(chunk) }
            } catch (e: IllegalStateException) {
                if (e.message?.contains("HTTP 429") == true || e.message?.contains("HTTP 5") == true) {
                    if (++attempt >= maxRetries) throw e
                    // backoff outside the permit: a rate-limit wave must not
                    // park the process-wide concurrency budget
                    kotlinx.coroutines.delay(1500L * attempt)
                } else {
                    throw e
                }
            }
        }
    }

    private suspend fun requestChunk(chunk: List<Pair<Double, Double>>): List<Double> {
        val lats = chunk.joinToString(",") { it.first.toString() }
        val lons = chunk.joinToString(",") { it.second.toString() }
        val url = "$base/v1/elevation?latitude=$lats&longitude=$lons"
        val resp = net.getJson(url, ElevationResponse.serializer())
        if (resp.error) throw IllegalStateException("Elevation error: ${resp.reason}")
        return resp.elevation
    }

    companion object {
        /** chunks fetched in parallel: enough to hide latency, small enough to respect the host */
        const val MAX_CHUNKS_IN_FLIGHT = 4

        /** process-wide bound: concurrent plans must not multiply the host load */
        private val chunksInFlight = Semaphore(MAX_CHUNKS_IN_FLIGHT)
    }
}

/**
 * Open-Meteo current weather (free, no key).
 */
class WeatherClient(
    private val net: NetClient,
    baseUrl: String = OPEN_METEO_BASE_URL,
) : com.mg4.routeplanner.route.WeatherFetcher {

    private val base = baseUrl.trimEnd('/')

    override suspend fun current(lat: Double, lon: Double): WeatherResponse {
        val url = "$base/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,wind_speed_10m,wind_direction_10m&forecast_days=1"
        return net.getJson(url, WeatherResponse.serializer())
    }
}
