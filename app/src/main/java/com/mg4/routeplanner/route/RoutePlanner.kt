package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.GeoTools
import com.mg4.routeplanner.data.VehicleProfile
import com.mg4.routeplanner.data.net.ElevationClient
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmClient
import com.mg4.routeplanner.data.net.WeatherClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.max

data class RoutePoint(
    val latitude: Double,
    val longitude: Double,
    val elevationM: Double,
    val cumulativeKm: Double,
    val soc: Double,
)

data class ChargingStop(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val powerKw: Double,
    val connector: String,
    val arrivalSoc: Double,
    val targetSoc: Double,
    val chargeKwh: Double,
    val chargeMinutes: Double,
    val distanceFromStartKm: Double,
    val detourKm: Double,
    val arrivalMinutes: Double,
)

data class PlanResult(
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val distanceKm: Double,
    val durationMinutes: Double,
    val avgSpeedKmh: Double,
    val elevationGainM: Double,
    val elevationLossM: Double,
    val startSoc: Double,
    val arrivalSoc: Double,
    val totalEnergyKwh: Double,
    val geometryPolyline6: String,
    val points: List<RoutePoint>,
    val stops: List<ChargingStop>,
) {
    val hasChargingStops: Boolean get() = stops.isNotEmpty()
}

/**
 * ABRP-style charger-aware route planner with adaptive backtracking.
 *
 * 1. Route with OSRM, simulate battery drain along the polyline.
 * 2. When SoC drops below the threshold, search candidate fast chargers along
 *    the WHOLE remaining leg, gated by the user's minimum charger-arrival
 *    SoC (no diving below it). Each candidate is charged to an EXACT target
 *    (drop to the destination + the user's destination arrival buffer — no
 *    tolerance, no overshoot) and re-routed probe -> charger -> destination;
 *    pick the one minimizing arrival time (feasible-first).
 * 3. Commit the stop, continue on the real onward leg.
 * 4. If a leg finds no usable charger — or real elevation shows the winner is
 *    unreachable — BACKTRACK like ABRP: unwind the committed stops and
 *    re-charge longer at the previous one (+10% steps up to the cap), then
 *    re-run its onward leg. If that fails too, unwind one stop further up.
 *    Only when the whole stack has been tried (including a 40 km search
 *    radius) does the plan fail.
 */
class RoutePlanner(
    private val vehicle: VehicleProfile,
    private val calibration: Calibration,
    private val osrm: OsrmClient,
    private val elevation: ElevationClient,
    private val weatherClient: WeatherClient,
    private val ocm: OcmClient,
) {

    private val model = ConsumptionModel(vehicle, calibration)
    private val usableKwh = vehicle.batteryUsableKwh
    private val bufferSoc = vehicle.arrivalBufferSoc
    private val thresholdSoc = vehicle.chargeThresholdSoc

    /**
     * Live consumption factor (OBD-driven, see LiveProjection) applied to the
     * whole plan. Set before plan(); 1.0 = neutral.
     */
    fun setLiveConsumptionFactor(f: Double) {
        model.biasOverride = f.coerceIn(0.6, 1.6)
    }

    /**
     * Live HV pack temperature (°C) from OBD: replaces the ambient temperature
     * for the battery thermal load and cold-efficiency derate. null = weather.
     */
    fun setBatteryTempC(t: Double?) {
        model.batteryTempOverrideC = t
    }

    private data class Sample(val lat: Double, val lon: Double, val elev: Double)

    /**
     * SoC-independent leg data. Simulating a leg costs network calls
     * (elevation); caching by geometry turns repeated evaluation
     * (per charger x charge target) into arithmetic.
     */
    private data class LegProfile(
        val samples: List<Sample>,
        val energyAt: DoubleArray,
        val gainAt: DoubleArray,
        val lossAt: DoubleArray,
        val cumKmAt: DoubleArray,
        val avgSpeedKmh: Double,
    )

    private data class SimResult(
        val profile: LegProfile,
        val socAt: DoubleArray,
        val arrivalSoc: Double,
        val lowSoc: Double,
        val lowIndex: Int,
    )

    private val profileCache = HashMap<String, LegProfile>()
    private val flatProfileCache = HashMap<String, LegProfile>()
    private val chargerCache = HashMap<String, List<OcmClient.Charger>>()
    /** OSRM results keyed by start/end, reused across retries */
    private val osrmCache = HashMap<String, OsrmRouteLike>()
    /** weather is constant per plan(); cached profiles depend on it */
    private var weatherCurrent = WeatherSample(20.0, 0.0)
    /** per-plan charging settings (defaults from the vehicle profile) */
    private var currentBuffer = bufferSoc
    private var currentChargerArrival = thresholdSoc
    private var currentMaxCharge = vehicle.maxChargeSoc

    /** live planning-stage reporter — the UI shows the latest stage on the Plan button */
    var onProgress: ((String) -> Unit)? = null

    private fun report(stage: String) {
        onProgress?.invoke(stage)
    }

    private data class Candidate(
        val charger: OcmClient.Charger,
        /** sample index along the current leg where the car leaves the route */
        val departureIndex: Int,
        /** SoC at the departure point (may be below the threshold: degraded mode) */
        val departureSoc: Double,
        val legA: OsrmRouteLike,
        val legB: OsrmRouteLike,
        val chargeTarget: Double,
        val chargeMinutes: Double,
        val arrivalTimeSec: Double,
        val detourKm: Double,
        /** charged SoC reaches destination with buffer */
        val isFeasible: Boolean,
    )

    private data class OsrmRouteLike(val distanceM: Double, val durationSec: Double, val geometry: String)

    /** mutable per-plan accumulators; rewound when backtracking */
    private class PlanState(
        var cumKm: Double,
        var cumEnergy: Double,
        var gainTotal: Double,
        var lossTotal: Double,
        var driveSec: Double,
    )

    /** snapshot of the state at the start of a committed leg (for unwind) */
    private data class LegFrame(
        val basePointIdx: Int,
        val droppedFirst: Boolean,
        val baseKm: Double,
        val baseEnergy: Double,
        val baseGain: Double,
        val baseLoss: Double,
        val baseDriveSec: Double,
    )

    /** a charger found near a probe point, with the departure info for that probe */
    private data class ChargerProbe(
        val charger: OcmClient.Charger,
        val departureIndex: Int,
        val departureSoc: Double,
    )

    /** outcome of committing one charger at one charge target */
    private sealed class CommitOutcome {
        /** the whole route is solved; sim = final leg's simulation */
        data class Solved(val sim: SimResult) : CommitOutcome()
        /** deeper levels failed: unwind and try a higher charge target at this stop */
        object DeeperFailed : CommitOutcome()
        /** this charger is unreachable with real elevation: re-pick another one */
        object WinnerUnreachable : CommitOutcome()
    }

    /**
     * State + search logic for one plan() run. The recursion mirrors the route:
     * each level commits one charging stop and recurses on the real onward leg;
     * a failed subtree is unwound (points, state, stops, used chargers) and the
     * level retries with a higher charge target — ABRP-style backtracking.
     */
    private inner class PlannerSession(
        private val endLat: Double,
        private val endLon: Double,
    ) {
        val allPoints = mutableListOf<RoutePoint>()
        val stops = mutableListOf<ChargingStop>()
        val usedChargerIds = mutableSetOf<Long>()
        val state = PlanState(0.0, 0.0, 0.0, 0.0, 0.0)
        /** lowest SoC seen on any simulated leg (for the failure message) */
        var minSocSeen = 1.0
        private var attempts = 0

        suspend fun planLeg(route: OsrmRouteLike, startSoc: Double, depth: Int): SimResult? {
            if (depth > 20 || ++attempts > 60) return null
            report("Simulating battery drain…")
            val sim = simulate(route, startSoc)
            if (sim.lowSoc < minSocSeen) minSocSeen = sim.lowSoc
            val appended = appendSamples(
                allPoints, sim.profile.samples, sim.socAt, sim.profile.cumKmAt, state.cumKm,
            )
            val droppedFirst = appended < sim.profile.samples.size

            if (sim.arrivalSoc >= currentBuffer) {
                state.cumEnergy += sim.profile.energyAt.last()
                state.gainTotal += sim.profile.gainAt.last()
                state.lossTotal += sim.profile.lossAt.last()
                state.driveSec += route.durationSec
                state.cumKm += route.distanceM / 1000.0
                return sim
            }

            val frame = LegFrame(
                basePointIdx = allPoints.size - appended,
                droppedFirst = droppedFirst,
                baseKm = state.cumKm,
                baseEnergy = state.cumEnergy,
                baseGain = state.gainTotal,
                baseLoss = state.lossTotal,
                baseDriveSec = state.driveSec,
            )

            // ABRP-style: try candidate chargers at this level, excluding the
            // ones that already failed (unreachable with real elevation, or no
            // solution downstream at any charge target)
            val failedChargers = mutableSetOf<Long>()
            while (true) {
                val chosen = chooseStop(sim, route, failedChargers) ?: return null
                var target = chosen.chargeTarget
                while (true) {
                    when (val out = commitStop(chosen, target, frame, sim, route, depth + 1)) {
                        is CommitOutcome.Solved -> return out.sim
                        is CommitOutcome.WinnerUnreachable -> {
                            report("Charger unreachable on real terrain — trying another…")
                            failedChargers.add(chosen.charger.id)
                            break
                        }
                        is CommitOutcome.DeeperFailed -> {
                            val raised = nextTargetAbove(target)
                            if (raised != null) {
                                report("No route ahead — charging longer at this stop…")
                                target = raised
                            } else {
                                report("No solution with that charger — trying another…")
                                failedChargers.add(chosen.charger.id)
                                break
                            }
                        }
                    }
                }
            }
        }

        /**
         * Full search ladder: probe the whole remaining leg, then widen the
         * radius around the threshold crossing if that found nothing.
         */
        private suspend fun chooseStop(sim: SimResult, route: OsrmRouteLike, failedChargers: Set<Long>): Candidate? {
            report("Searching chargers near the route…")
            var candidates = collectChargers(sim, maxRadius = 20.0, failed = failedChargers)
            if (candidates.isEmpty()) {
                report("Widening charger search to 40 km…")
                candidates = collectChargers(sim, maxRadius = 40.0, focused = true, failed = failedChargers)
            }
            android.util.Log.d(
                "Planner",
                "chooseStop: ${candidates.size} candidates, leg=${route.distanceM / 1000.0}km, " +
                    "samples=${sim.profile.samples.size}, lowIdx=${sim.lowIndex}, " +
                    "lowSoc=${String.format(java.util.Locale.US, "%.2f", sim.lowSoc)}"
            )
            if (candidates.isEmpty()) return null
            val total = candidates.size
            val scored = java.util.concurrent.atomic.AtomicInteger(0)
            val evaluated = coroutineScope {
                candidates.map { c ->
                    async {
                        val r = evaluateCandidate(c, sim, endLat, endLon, route.distanceM)
                        report("Scoring chargers (${scored.incrementAndGet()}/$total)…")
                        r
                    }
                }.awaitAll().filterNotNull()
            }
            android.util.Log.d(
                "Planner",
                "chooseStop: ${candidates.size} candidates → ${evaluated.size} evaluated, " +
                    "failed=${failedChargers.size}"
            )
            if (evaluated.isEmpty()) return null
            val feasibleBest = evaluated.filter { it.isFeasible }.minByOrNull { it.arrivalTimeSec }
            return feasibleBest ?: evaluated.minByOrNull { it.arrivalTimeSec }
        }

        /**
         * Commits the stop at the chosen departure probe, then recurses on the
         * real onward leg. On failure everything is restored to the state
         * before this stop so the caller can retry with a higher target.
         */
        private suspend fun commitStop(
            chosen: Candidate,
            target: Double,
            frame: LegFrame,
            sim: SimResult,
            route: OsrmRouteLike,
            depth: Int,
        ): CommitOutcome {
            val dep = chosen.departureIndex
            state.cumEnergy = frame.baseEnergy + sim.profile.energyAt[dep]
            state.gainTotal = frame.baseGain + sim.profile.gainAt[dep]
            state.lossTotal = frame.baseLoss + sim.profile.lossAt[dep]
            state.cumKm = frame.baseKm + sim.profile.cumKmAt[dep]
            val lowSec = frame.baseDriveSec +
                (if (sim.profile.avgSpeedKmh > 0) sim.profile.cumKmAt[dep] / sim.profile.avgSpeedKmh * 3600.0 else 0.0)

            // real elevation for the winning detour only — checked BEFORE any
            // geometry is touched so a dead winner can be re-picked cleanly
            report("Verifying detour on real terrain…")
            val realLegA = legProfile(chosen.legA)
            val simAReal = simulateProfile(realLegA, chosen.departureSoc)
            if (simAReal.arrivalSoc < 0.02) {
                restoreState(frame)
                return CommitOutcome.WinnerUnreachable
            }

            // truncate the leg at the departure point (dedupe may have skipped sample 0)
            truncate(
                allPoints,
                when {
                    frame.droppedFirst && dep == 0 -> frame.basePointIdx
                    frame.droppedFirst -> frame.basePointIdx + dep
                    else -> frame.basePointIdx + dep + 1
                },
            )

            val realLegB = onwardLeg(chosen.charger, endLat, endLon)
            // detour = real path (dep -> charger -> dest) minus the original
            // route REMAINING from the departure point (not the whole leg)
            val remainingOrigM = route.distanceM - sim.profile.cumKmAt[dep] * 1000.0
            val detourKm = (chosen.legA.distanceM + realLegB.distanceM) / 1000.0 - remainingOrigM / 1000.0
            usedChargerIds.add(chosen.charger.id)

            appendSamples(allPoints, realLegA.samples, simAReal.socAt, realLegA.cumKmAt, state.cumKm)
            state.cumEnergy += simAReal.profile.energyAt.last()
            state.gainTotal += simAReal.profile.gainAt.last()
            state.lossTotal += simAReal.profile.lossAt.last()
            state.driveSec = lowSec + chosen.legA.durationSec
            val stopKm = state.cumKm + chosen.legA.distanceM / 1000.0

            // real terrain may put the arrival slightly above the flat estimate;
            // never charge below arrival, never beyond the user's cap
            val continueSoc = maxOf(simAReal.arrivalSoc, minOf(target, currentMaxCharge))
            stops += ChargingStop(
                name = chosen.charger.name,
                latitude = chosen.charger.latitude,
                longitude = chosen.charger.longitude,
                powerKw = chosen.charger.powerKw,
                connector = chosen.charger.connector,
                arrivalSoc = simAReal.arrivalSoc,
                targetSoc = continueSoc,
                chargeKwh = (continueSoc - simAReal.arrivalSoc) * usableKwh,
                chargeMinutes = model.chargeTimeMinutes(simAReal.arrivalSoc, continueSoc),
                distanceFromStartKm = stopKm,
                detourKm = max(0.0, detourKm),
                arrivalMinutes = state.driveSec / 60.0,
            )

            val result = planLeg(realLegB, continueSoc, depth)
            if (result != null) return CommitOutcome.Solved(result)

            // unwind: remove what THIS level appended (and everything deeper),
            // keep the leg samples up to the departure point for the retry
            truncate(
                allPoints,
                when {
                    frame.droppedFirst && dep == 0 -> frame.basePointIdx
                    frame.droppedFirst -> frame.basePointIdx + dep
                    else -> frame.basePointIdx + dep + 1
                },
            )
            restoreState(frame)
            stops.removeAt(stops.lastIndex)
            usedChargerIds.remove(chosen.charger.id)
            return CommitOutcome.DeeperFailed
        }

        private fun restoreState(frame: LegFrame) {
            state.cumKm = frame.baseKm
            state.cumEnergy = frame.baseEnergy
            state.gainTotal = frame.baseGain
            state.lossTotal = frame.baseLoss
            state.driveSec = frame.baseDriveSec
        }

        /**
         * Chargers near probe points along the whole leg — both sides of the
         * threshold crossing (earlier = charge early, later = lower arrival
         * SoC at the charger, down to the user's minimum charger-arrival).
         * Radius expands until non-empty ([maxRadius]); [focused] restricts the
         * probes to the crossing region for the desperate wider-radius pass.
         * Dedupes by charger id, keeping the earliest probe (most SoC margin).
         */
        private suspend fun collectChargers(
            sim: SimResult,
            maxRadius: Double,
            focused: Boolean = false,
            failed: Set<Long> = emptySet(),
        ): List<ChargerProbe> {
            val n = sim.profile.samples.size
            val step = max(1, n / 12)
            // crossing region is always probed: the grid may miss it, and it's
            // where the car can realistically divert (best departure SoC)
            val crossAdj = listOf(
                sim.lowIndex,
                (sim.lowIndex - step / 2).coerceIn(0, n - 1),
                (sim.lowIndex + step / 2).coerceIn(0, n - 1),
            )
            val probeIndices = if (focused) {
                val lo = (sim.lowIndex - 2 * step).coerceAtLeast(0)
                val hi = (sim.lowIndex + 2 * step).coerceAtMost(n - 1)
                (lo..hi).step(step).toMutableList()
                    .apply { addAll(crossAdj) }
                    .distinct()
                    .sorted()
            } else {
                (1 until n).step(step).toMutableList()
                    .apply { addAll(crossAdj) }
                    .distinct()
                    .sorted()
            }
            // probes where the battery can't reach a charger with the user's
            // minimum charger-arrival SoC are useless (no dive-below tolerance)
            val usableProbes = probeIndices.filter { sim.socAt[it] >= currentChargerArrival }

            val best = HashMap<Long, ChargerProbe>()
            for (idx in usableProbes) {
                val p = sim.profile.samples[idx]
                var radius = 4.0
                var found: List<OcmClient.Charger>
                do {
                    val key = "%.3f,%.3f,%d".format(p.lat, p.lon, radius.toInt())
                    found = chargerCache[key] ?: ocm.nearby(p.lat, p.lon, radius).chargers.also { chargerCache[key] = it }
                    radius += 4.0
                } while (found.isEmpty() && radius <= maxRadius)
                for (c in found) {
                    if (c.id in usedChargerIds || c.id in failed) continue
                    if (!best.containsKey(c.id)) best[c.id] = ChargerProbe(c, idx, sim.socAt[idx])
                }
            }
            // prefer operational, then powerful, then close to the crossing, then close to the probe
            return best.values
                .sortedWith(
                    compareByDescending<ChargerProbe> { it.charger.isOperational }
                        .thenByDescending { it.charger.powerKw }
                        .thenBy { abs(it.departureIndex - sim.lowIndex) }
                        .thenBy {
                            val s = sim.profile.samples[it.departureIndex]
                            GeoTools.distanceKm(s.lat, s.lon, it.charger.latitude, it.charger.longitude)
                        }
                )
                .take(6)
        }
    }

    suspend fun plan(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        startSoc: Double,
        tempC: Double? = null,
        headwindKmh: Double = 0.0,
        maxChargeSoc: Double = vehicle.maxChargeSoc,
        arrivalBufferSoc: Double = vehicle.arrivalBufferSoc,
        chargerArrivalSoc: Double = vehicle.chargeThresholdSoc,
    ): PlanResult {
        currentMaxCharge = maxChargeSoc.coerceIn(0.5, 0.95)
        currentBuffer = arrivalBufferSoc.coerceIn(0.0, 0.30)
        currentChargerArrival = chargerArrivalSoc.coerceIn(0.0, 0.30)
        report("Fetching route & weather…")
        var ahead: OsrmRouteLike? = null
        val weather = if (tempC != null) {
            WeatherSample(tempC, headwindKmh)
        } else {
            // sample weather at the route midpoint; reuse this route as the first leg
            val initial = osrm.route(startLat, startLon, endLat, endLon)
            ahead = toRouteLike(initial)
            val mid = GeoTools.decodePolyline(initial.geometry, 6)
                .let { pts -> pts[pts.size / 2] }
            val w = try {
                weatherClient.current(mid.first, mid.second)
            } catch (_: Exception) {
                null // weather down / rate-limited: plan with defaults rather than fail
            }
            WeatherSample(
                tempC = w?.current?.temperature_2m ?: 20.0,
                headwindKmh = w?.current?.wind_speed_10m?.times(0.5) ?: 0.0,
            )
        }

        weatherCurrent = weather
        profileCache.clear()
        flatProfileCache.clear()
        chargerCache.clear()
        osrmCache.clear()
        report("Routing start → destination…")
        val firstLeg = ahead ?: toRouteLike(osrm.route(startLat, startLon, endLat, endLon))

        val session = PlannerSession(endLat, endLon)
        val finalSim = session.planLeg(firstLeg, startSoc.coerceIn(0.0, 1.0), depth = 0)
            ?: throw IllegalStateException(
                "No reachable fast charger (CCS 50+ kW) found. Searched the whole route " +
                    "(probing ahead down to your ${"%.0f".format(currentChargerArrival * 100)}% charger-arrival minimum, " +
                    "widening to 40 km) " +
                    "and re-charged longer at earlier stops " +
                    "(${"%.0f".format(max(0.0, session.minSocSeen) * 100)}% was the lowest the battery got). " +
                    "Start with a higher SoC or pick a route near a motorway corridor."
            )

        val geometry = encodePolyline(session.allPoints.map { it.latitude to it.longitude })
        val totalMin = (session.state.driveSec + session.stops.sumOf { it.chargeMinutes * 60 }) / 60.0
        return PlanResult(
            startLat = startLat, startLon = startLon,
            endLat = endLat, endLon = endLon,
            distanceKm = session.state.cumKm,
            durationMinutes = totalMin,
            avgSpeedKmh = if (session.state.driveSec > 0) session.state.cumKm / (session.state.driveSec / 3600.0) else 90.0,
            elevationGainM = session.state.gainTotal,
            elevationLossM = session.state.lossTotal,
            startSoc = startSoc,
            arrivalSoc = finalSim.arrivalSoc.coerceIn(0.0, 1.0),
            totalEnergyKwh = session.state.cumEnergy,
            geometryPolyline6 = geometry,
            points = session.allPoints,
            stops = session.stops,
        )
    }

    private fun appendSamples(
        target: MutableList<RoutePoint>,
        samples: List<Sample>,
        socAt: DoubleArray,
        cumKmAt: DoubleArray,
        offsetKm: Double,
    ): Int {
        var appended = 0
        for (i in samples.indices) {
            if (i == 0 && target.isNotEmpty()) {
                val last = target.last()
                if (abs(last.latitude - samples[i].lat) < 1e-7 &&
                    abs(last.longitude - samples[i].lon) < 1e-7
                ) continue
            }
            target.add(
                RoutePoint(
                    latitude = samples[i].lat,
                    longitude = samples[i].lon,
                    elevationM = samples[i].elev,
                    cumulativeKm = offsetKm + cumKmAt[i],
                    soc = socAt[i],
                )
            )
            appended++
        }
        return appended
    }

    private fun truncate(list: MutableList<RoutePoint>, newSize: Int) {
        if (list.size > newSize) list.subList(newSize, list.size).clear()
    }

    /** backtracking: charge LONGER at the same stop (+10% steps up to the cap) */
    private fun nextTargetAbove(current: Double): Double? {
        if (current >= currentMaxCharge - 0.001) return null
        val next = current + 0.10
        return if (next <= currentMaxCharge + 0.001) next else currentMaxCharge
    }

    /** real onward route to the destination, cached per start/end */
    private suspend fun onwardLeg(charger: OcmClient.Charger, endLat: Double, endLon: Double): OsrmRouteLike =
        cachedRoute(charger.latitude, charger.longitude, endLat, endLon)

    /** flat-terrain profile for candidate scoring (no elevation network calls) */
    private fun flatProfile(route: OsrmRouteLike): LegProfile {
        flatProfileCache[route.geometry]?.let { return it }
        val coords = GeoTools.decodePolyline(route.geometry, 6)
        if (coords.size < 2) {
            throw IllegalStateException("Route too short or could not be resolved.")
        }
        val samples = decimate(coords, stepMeters = 400.0)
            .map { (lat, lon) -> Sample(lat, lon, 0.0) }
        val totalKm = route.distanceM / 1000.0
        val avgSpeed = if (route.durationSec > 0) totalKm / (route.durationSec / 3600.0) else 90.0
        val n = samples.size
        val energyAt = DoubleArray(n)
        val gainAt = DoubleArray(n)
        val lossAt = DoubleArray(n)
        val cumKmAt = DoubleArray(n)
        for (i in 1 until n) {
            val stepKm = GeoTools.distanceKm(
                samples[i - 1].lat, samples[i - 1].lon,
                samples[i].lat, samples[i].lon,
            )
            cumKmAt[i] = cumKmAt[i - 1] + stepKm
            energyAt[i] = energyAt[i - 1] +
                model.energyKwh(stepKm, avgSpeed, 0.0, 0.0, weatherCurrent.tempC, weatherCurrent.headwindKmh)
        }
        val profile = LegProfile(samples, energyAt, gainAt, lossAt, cumKmAt, avgSpeed)
        if (flatProfileCache.size < 128) flatProfileCache[route.geometry] = profile
        return profile
    }

    /** straight-line leg estimate (distance × road factor, ~95 km/h) */
    private fun estimateLeg(startLat: Double, startLon: Double, endLat: Double, endLon: Double): OsrmRouteLike {
        val straightKm = GeoTools.distanceKm(startLat, startLon, endLat, endLon)
        val distKm = straightKm * 1.3
        val speed = 95.0
        return OsrmRouteLike(
            distanceM = distKm * 1000.0,
            durationSec = distKm / speed * 3600.0,
            geometry = "",
        )
    }

    /**
     * Scores one charger with flat terrain + estimated onward leg.
     * Runs concurrently for all candidates.
     */
    private suspend fun evaluateCandidate(
        probe: ChargerProbe,
        sim: SimResult,
        endLat: Double,
        endLon: Double,
        aheadLegDistM: Double,
    ): Candidate? {
        return try {
            val dep = sim.profile.samples[probe.departureIndex]
            val legA = cachedRoute(dep.lat, dep.lon, probe.charger.latitude, probe.charger.longitude)
            val simA = simulateProfile(flatProfile(legA), probe.departureSoc)
            if (simA.arrivalSoc < 0.02) {
                android.util.Log.d(
                    "Planner",
                    "cand rejected: ${probe.charger.name.take(24)} depSoc=${"%.1f".format(probe.departureSoc * 100)}% " +
                        "arr=${"%.1f".format(simA.arrivalSoc * 100)}% (unreachable)"
                )
                return null // can't reach this charger
            }

            val legB = estimateLeg(probe.charger.latitude, probe.charger.longitude, endLat, endLon)
            val flatSpeed = simA.profile.avgSpeedKmh
            val kwhPerKm = model.energyKwh(1.0, flatSpeed, 0.0, 0.0, weatherCurrent.tempC, weatherCurrent.headwindKmh)
            val socDropB = (legB.distanceM / 1000.0) * kwhPerKm / usableKwh
            // detour measured against the route REMAINING from the departure point
            val remainingOrigM = aheadLegDistM - sim.profile.cumKmAt[probe.departureIndex] * 1000.0

            // EXACT target: charge only enough to arrive at the destination
            // with exactly the user's arrival buffer (no coarse ladder, no
            // overshoot). Never below the arrival (no "discharge to charge").
            // Infeasible (even max charge can't reach it): charge the MINIMUM
            // and let backtracking (+10%) converge to just-enough — charging
            // to max here would over-charge whenever downstream adds a stop.
            val exactTarget = socDropB + currentBuffer
            val feasible = exactTarget <= currentMaxCharge + 0.001
            val minCharge = simA.arrivalSoc + 0.005
            val target = if (feasible) maxOf(exactTarget, minCharge)
            else minOf(minCharge, currentMaxCharge)
            val chargeMin = model.chargeTimeMinutes(simA.arrivalSoc, target)
            val arrivalSec = legA.durationSec + chargeMin * 60 + legB.durationSec
            val detourKm = (legA.distanceM + legB.distanceM) / 1000.0 - remainingOrigM / 1000.0
            Candidate(
                charger = probe.charger,
                departureIndex = probe.departureIndex,
                departureSoc = probe.departureSoc,
                legA = legA,
                legB = legB,
                chargeTarget = target,
                chargeMinutes = chargeMin,
                arrivalTimeSec = arrivalSec,
                detourKm = max(0.0, detourKm),
                isFeasible = feasible,
            )
        } catch (e: Exception) {
            // one degenerate candidate (empty route, network blip) must not abort the plan
            android.util.Log.d("Planner", "cand failed: ${probe.charger.name.take(24)} — ${e.message?.take(60)}")
            null
        }
    }

    private fun toRouteLike(r: com.mg4.routeplanner.data.net.OsrmRoute): OsrmRouteLike =
        OsrmRouteLike(r.distance, r.duration, r.geometry)

    private suspend fun cachedRoute(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): OsrmRouteLike {
        val key = "%.6f,%.6f->%.6f,%.6f".format(fromLat, fromLon, toLat, toLon)
        return osrmCache.getOrPut(key) {
            toRouteLike(osrm.route(fromLat, fromLon, toLat, toLon))
        }
    }

    /**
     * Loads (or reuses) the SoC-independent profile of a route. This is the
     * only place that fetches elevation, so repeated evaluation is cheap.
     * Falls back to flat elevation if the elevation service is unavailable.
     */
    private suspend fun legProfile(route: OsrmRouteLike): LegProfile {
        profileCache[route.geometry]?.let { return it }
        val coords = GeoTools.decodePolyline(route.geometry, 6)
        if (coords.size < 2) {
            throw IllegalStateException("Route too short or could not be resolved.")
        }
        val samplesRaw = decimate(coords, stepMeters = 400.0)
        val elevations = try {
            val e = elevation.elevations(samplesRaw)
            if (e.size != samplesRaw.size) {
                throw IllegalStateException("elevation count mismatch")
            }
            e
        } catch (_: Exception) {
            // service down / rate-limited: plan on flat terrain rather than fail
            List(samplesRaw.size) { 0.0 }
        }
        val samples = samplesRaw.mapIndexed { i, (lat, lon) -> Sample(lat, lon, elevations[i]) }
        val totalKm = route.distanceM / 1000.0
        val avgSpeed = if (route.durationSec > 0) totalKm / (route.durationSec / 3600.0) else 90.0

        val n = samples.size
        val energyAt = DoubleArray(n)
        val gainAt = DoubleArray(n)
        val lossAt = DoubleArray(n)
        val cumKmAt = DoubleArray(n)
        var prevElev = samples.first().elev
        for (i in 1 until n) {
            val stepKm = GeoTools.distanceKm(
                samples[i - 1].lat, samples[i - 1].lon,
                samples[i].lat, samples[i].lon,
            )
            cumKmAt[i] = cumKmAt[i - 1] + stepKm
            val elev = samples[i].elev
            val g = max(0.0, elev - prevElev)
            val l = max(0.0, prevElev - elev)
            val e = model.energyKwh(stepKm, avgSpeed, g, l, weatherCurrent.tempC, weatherCurrent.headwindKmh)
            energyAt[i] = energyAt[i - 1] + e
            gainAt[i] = gainAt[i - 1] + g
            lossAt[i] = lossAt[i - 1] + l
            prevElev = elev
        }
        val profile = LegProfile(samples, energyAt, gainAt, lossAt, cumKmAt, avgSpeed)
        if (profileCache.size < 128) profileCache[route.geometry] = profile
        return profile
    }

    /** pure SoC math over a cached profile */
    private fun simulateProfile(profile: LegProfile, startSoc: Double): SimResult {
        val n = profile.samples.size
        val socAt = DoubleArray(n)
        var lowSoc = startSoc
        var lowIndex = 0
        socAt[0] = startSoc
        for (i in 1 until n) {
            val soc = startSoc - profile.energyAt[i] / usableKwh
            socAt[i] = soc
            if (soc < lowSoc) {
                lowSoc = soc
                lowIndex = i
            }
        }
        // diversion point: FIRST sample at/below the charge threshold, so we
        // still have range to reach a charger. Fall back to the lowest point.
        val thresholdIndex = (0 until n).firstOrNull { socAt[it] <= thresholdSoc } ?: lowIndex
        return SimResult(
            profile = profile,
            socAt = socAt,
            arrivalSoc = socAt.last(),
            lowSoc = lowSoc,
            lowIndex = thresholdIndex,
        )
    }

    private suspend fun simulate(route: OsrmRouteLike, startSoc: Double): SimResult =
        simulateProfile(legProfile(route), startSoc)

    private fun decimate(coords: List<Pair<Double, Double>>, stepMeters: Double): List<Pair<Double, Double>> {
        val out = mutableListOf(coords.first())
        var last = coords.first()
        var acc = 0.0
        for (i in 1 until coords.size) {
            val c = coords[i]
            acc += GeoTools.distanceKm(last.first, last.second, c.first, c.second) * 1000.0
            if (acc >= stepMeters) {
                out.add(c)
                last = c
                acc = 0.0
            }
        }
        if (out.last() != coords.last()) out.add(coords.last())
        return out
    }

    private fun encodePolyline(coords: List<Pair<Double, Double>>, precision: Int = 6): String {
        val factor = if (precision == 6) 1e6 else 1e5
        val sb = StringBuilder()
        var prevLat = 0L
        var prevLon = 0L
        for ((lat, lon) in coords) {
            val lat5 = (lat * factor).toLong()
            val lon5 = (lon * factor).toLong()
            sb.append(encodeValue(lat5 - prevLat))
            sb.append(encodeValue(lon5 - prevLon))
            prevLat = lat5
            prevLon = lon5
        }
        return sb.toString()
    }

    private fun encodeValue(v: Long): String {
        var value = if (v < 0) (v shl 1).inv() else v shl 1
        val sb = StringBuilder()
        while (value >= 0x20) {
            val b = ((value and 0x1f) + 0x20 + 63).toInt()
            sb.append(b.toChar())
            value = value shr 5
        }
        sb.append((value + 63).toInt().toChar())
        return sb.toString()
    }

    private data class WeatherSample(val tempC: Double, val headwindKmh: Double)
}
