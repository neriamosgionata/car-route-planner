package com.mg4.routeplanner.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.VehicleProfile
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.data.net.ElevationClient
import com.mg4.routeplanner.data.net.Geocoder
import com.mg4.routeplanner.data.net.NetClient
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmClient
import com.mg4.routeplanner.data.net.WeatherClient
import com.mg4.routeplanner.location.hasFineLocation
import com.mg4.routeplanner.NavReplanStatus
import com.mg4.routeplanner.sanitizedReplanError
import com.mg4.routeplanner.route.PlanResult
import com.mg4.routeplanner.route.RoutePlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlanViewModel(app: Application) : AndroidViewModel(app) {

    data class UiState(
        val vehicle: VehicleProfile = VehicleRegistry.default,
        val startLat: String = "",
        val startLon: String = "",
        val startLabel: String = "",
        val endLat: String = "",
        val endLon: String = "",
        val endLabel: String = "",
        val startSoc: Float = 1.0f,
        val maxChargeSoc: Float = 0.80f,
        val arrivalBufferSoc: Float = 0.10f,
        val chargerArrivalSoc: Float = RouteState.DEFAULT_CHARGER_ARRIVAL_SOC.toFloat(),
        val roadMode: com.mg4.routeplanner.route.RoadMode = com.mg4.routeplanner.route.RoadMode.BOTH,
        val plan: PlanResult? = null,
        val error: String? = null,
        val busy: Boolean = false,
        /** live planning stage, shown on the Plan button while busy */
        val progress: String = "",
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val calibration = CalibrationStore(app)
    private val roadModeStore = com.mg4.routeplanner.data.RoadModeStore(app)

    init {
        val mode = roadModeStore.roadMode
        RouteState.roadMode = mode
        _state.value = _state.value.copy(roadMode = mode)
    }

    fun setVehicle(id: String) {
        RouteState.vehicleId = id
        _state.value = _state.value.copy(vehicle = VehicleRegistry.byId(id))
    }

    private data class PlanRequest(
        val startLat: Double,
        val startLon: Double,
        val endLat: Double,
        val endLon: Double,
        val startSoc: Float,
        val maxChargeSoc: Float,
        val arrivalBufferSoc: Float,
        val chargerArrivalSoc: Float,
        val roadMode: com.mg4.routeplanner.route.RoadMode,
    )

    private fun clearPlanState() {
        RouteState.plan = null
        RouteState.navigating = false
    }

    fun setStart(lat: String, lon: String, label: String = "") {
        _state.value = _state.value.copy(
            startLat = lat, startLon = lon, startLabel = label, error = null, plan = null
        )
        clearPlanState()
    }

    fun setEnd(lat: String, lon: String, label: String = "") {
        _state.value = _state.value.copy(
            endLat = lat, endLon = lon, endLabel = label, error = null, plan = null
        )
        clearPlanState()
    }

    fun swapStartEnd() {
        val s = _state.value
        _state.value = s.copy(
            startLat = s.endLat, startLon = s.endLon, startLabel = s.endLabel,
            endLat = s.startLat, endLon = s.startLon, endLabel = s.startLabel,
            plan = null,
        )
        clearPlanState()
    }

    /** OSM place search (Nominatim); debounce in the UI. */
    suspend fun geocode(query: String): List<Geocoder.Place> = withContext(Dispatchers.IO) {
        Geocoder(NetClient()).search(query)
    }

    /** chargers near a point (used by the map charger layer) */
    suspend fun fetchChargers(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double = 50.0,
        fastOnly: Boolean = true,
        limit: Int = 100,
    ): List<com.mg4.routeplanner.data.net.OcmClient.Charger> =
        withContext(Dispatchers.IO) {
            OcmClient(
                NetClient(),
                com.mg4.routeplanner.data.EnvStore.get(com.mg4.routeplanner.data.EnvStore.KEY_OCM_API_KEY)
            ).nearby(lat, lon, radiusKm, minPowerKw, limit, fastOnly).chargers
        }

    fun setStartSoc(soc: Float) {
        _state.value = _state.value.copy(startSoc = soc)
    }

    fun setMaxChargeSoc(v: Float) {
        _state.value = _state.value.copy(maxChargeSoc = v)
    }

    fun setArrivalBufferSoc(v: Float) {
        _state.value = _state.value.copy(arrivalBufferSoc = v)
    }

    fun setChargerArrivalSoc(v: Float) {
        _state.value = _state.value.copy(chargerArrivalSoc = v)
    }

    fun setRoadMode(mode: com.mg4.routeplanner.route.RoadMode) {
        _state.value = _state.value.copy(roadMode = mode, error = null, plan = null)
        RouteState.roadMode = mode
        com.mg4.routeplanner.data.RoadModeStore(getApplication()).roadMode = mode
        clearPlanState()
    }

    fun clearRoute() {
        _state.value = _state.value.copy(plan = null)
        clearPlanState()
    }

    /** ABRP-style: flip the navigation flag; the OBD service picks up the
     *  false→true edge, resets the trip anchor and starts live projection.
     *  The UI polls RouteState.navigating (car app can also flip it). */
    fun startNavigation() {
        RouteState.navTripId++
        RouteState.navigating = true
        RouteState.clearPlanFrame()
        RouteState.navReplanStatus = NavReplanStatus.IDLE
        RouteState.navReplanError = null
        if (hasFineLocation()) {
            com.mg4.routeplanner.location.NavLocationService.start(getApplication())
        }
    }

    /** Late permission grant while navigating: start GPS tracking now. */
    fun onLocationPermissionGranted() {
        if (RouteState.navigating && hasFineLocation()) {
            com.mg4.routeplanner.location.NavLocationService.start(getApplication())
        }
    }

    fun stopNavigation() {
        RouteState.navigating = false
        com.mg4.routeplanner.location.NavLocationService.stop(getApplication())
    }

    /**
     * Deviation re-plan from a GPS fix (U4): runs without the OBD service, so
     * it works with or without a dongle.
     */
    fun requestDeviationReplan(lat: Double, lon: Double) {
        val active = RouteState.plan ?: return
        if (!RouteState.navigating) return
        if (!RouteState.replanInFlight.compareAndSet(false, true)) return
        RouteState.navReplanStatus = NavReplanStatus.ACTIVE
        RouteState.navReplanError = null
        val capturedTrip = RouteState.navTripId
        val s = _state.value
        viewModelScope.launch {
            try {
                val socFraction = com.mg4.routeplanner.obd.ObdState.liveSocFraction()
                    ?: predictedSocAt(active.points, lat, lon)
                    ?: return@launch
                val net = NetClient()
                val planner = RoutePlanner(
                    vehicle = s.vehicle,
                    calibration = calibration,
                    osrm = OsrmClient(net),
                    elevation = ElevationClient(net),
                    weatherClient = WeatherClient(net),
                    ocm = com.mg4.routeplanner.data.ChargerSourcing.create(getApplication(), net),
                    label = "replan",
                    roadMode = active.usedRoadMode,
                )
                planner.setLiveConsumptionFactor(currentLiveFactor() ?: 1.0)
                planner.setBatteryTempC(com.mg4.routeplanner.obd.ObdState.livePackTempC())
                val result = withContext(Dispatchers.IO) {
                    planner.plan(
                        lat, lon, active.endLat, active.endLon, socFraction,
                        maxChargeSoc = RouteState.maxChargeSoc,
                        arrivalBufferSoc = RouteState.arrivalBufferSoc,
                        chargerArrivalSoc = RouteState.chargerArrivalSoc,
                    )
                }
                if (RouteState.navigating && RouteState.navTripId == capturedTrip &&
                    RouteState.plan?.points === active.points
                ) {
                    RouteState.plan = result
                    RouteState.rebasePlanFrame(
                        com.mg4.routeplanner.obd.ObdState.tripKmDriven,
                        socFraction * 100.0, // percent, like the trip anchor
                    )
                    RouteState.navReplanStatus = NavReplanStatus.IDLE
                    RouteState.navReplanError = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                RouteState.navReplanStatus = NavReplanStatus.FAILED
                RouteState.navReplanError = sanitizedReplanError(e)
            } finally {
                RouteState.replanInFlight.set(false)
                if (RouteState.navReplanStatus == NavReplanStatus.ACTIVE) {
                    RouteState.navReplanStatus = NavReplanStatus.IDLE
                }
            }
        }
    }

    private fun hasFineLocation(): Boolean =
        getApplication<Application>().hasFineLocation()

    fun plan() {
        val s = _state.value
        val startLat = s.startLat.toDoubleOrNull()
        val startLon = s.startLon.toDoubleOrNull()
        val endLat = s.endLat.toDoubleOrNull()
        val endLon = s.endLon.toDoubleOrNull()
        if (startLat == null || startLon == null || endLat == null || endLon == null) {
            _state.value = s.copy(error = "Start and destination must be valid lat,lon numbers")
            return
        }
        // live OBD SoC takes priority over the slider when connected and fresh
        val startSoc = com.mg4.routeplanner.obd.ObdState.liveSocFraction()?.toFloat() ?: s.startSoc
        if (startSoc <= 0f) {
            _state.value = s.copy(error = "Start SoC must be > 0%")
            return
        }
        _state.value = s.copy(busy = true, error = null)
        // snapshot the requested inputs; drop the result if the user edits them mid-plan
        val requested = PlanRequest(
            startLat, startLon, endLat, endLon,
            startSoc, s.maxChargeSoc, s.arrivalBufferSoc, s.chargerArrivalSoc, s.roadMode,
        )
        viewModelScope.launch {
            try {
                val net = NetClient()
                val planner = RoutePlanner(
                    vehicle = s.vehicle,
                    calibration = calibration,
                    osrm = OsrmClient(net),
                    elevation = ElevationClient(net),
                    weatherClient = WeatherClient(net),
                    ocm = com.mg4.routeplanner.data.ChargerSourcing.create(getApplication(), net),
                    label = "plan",
                    roadMode = s.roadMode,
                )
                planner.onProgress = { stage ->
                    _state.value = _state.value.copy(progress = stage)
                }
                // while navigating, a phone re-plan must use the same live
                // consumption factor / pack temperature as a background re-plan
                planner.setLiveConsumptionFactor(currentLiveFactor() ?: 1.0)
                planner.setBatteryTempC(com.mg4.routeplanner.obd.ObdState.livePackTempC())
                val result = withContext(Dispatchers.IO) {
                    planner.plan(
                        startLat, startLon, endLat, endLon, startSoc.toDouble(),
                        maxChargeSoc = s.maxChargeSoc.toDouble(),
                        arrivalBufferSoc = s.arrivalBufferSoc.toDouble(),
                        chargerArrivalSoc = s.chargerArrivalSoc.toDouble(),
                    )
                }
            val now = _state.value
            val stale = now.startLat.toDoubleOrNull() != requested.startLat ||
                now.startLon.toDoubleOrNull() != requested.startLon ||
                now.endLat.toDoubleOrNull() != requested.endLat ||
                now.endLon.toDoubleOrNull() != requested.endLon ||
                now.startSoc != s.startSoc ||
                now.maxChargeSoc != requested.maxChargeSoc ||
                now.arrivalBufferSoc != requested.arrivalBufferSoc ||
                now.chargerArrivalSoc != requested.chargerArrivalSoc ||
                now.roadMode != requested.roadMode
            if (stale) {
                // inputs changed mid-plan: discard the result but release the loader
                _state.value = _state.value.copy(busy = false, progress = "")
                return@launch
            }
            RouteState.plan = result
            // remember the charging settings for background re-plans while navigating
            RouteState.maxChargeSoc = requested.maxChargeSoc.toDouble()
            RouteState.arrivalBufferSoc = requested.arrivalBufferSoc.toDouble()
            RouteState.chargerArrivalSoc = requested.chargerArrivalSoc.toDouble()
            _state.value = _state.value.copy(busy = false, plan = result, progress = "")
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    error = e.message ?: e.javaClass.simpleName,
                    progress = "",
                )
            }
        }
    }

    companion object {
        // API keys are configured via the Config tab (EnvStore), no code changes needed.
    }

    /**
     * Live OBD consumption factor of the active trip, or null when not
     * navigating / no usable OBD data. Used to seed a phone-triggered re-plan.
     */
    private fun currentLiveFactor(): Double? {
        if (!RouteState.navigating) return null
        val plan = RouteState.plan ?: return null
        val anchor = com.mg4.routeplanner.obd.ObdState.tripStartSoc.value ?: return null
        val soc = com.mg4.routeplanner.obd.ObdState.readings.value.soc ?: return null
        return com.mg4.routeplanner.route.LiveProjection.liveFactor(
            plan, anchor,
            com.mg4.routeplanner.obd.ObdState.tripAnchorKm,
            com.mg4.routeplanner.obd.ObdState.tripKmDriven,
            soc,
            com.mg4.routeplanner.obd.ObdState.socHistorySnapshot(),
        )
    }
}
