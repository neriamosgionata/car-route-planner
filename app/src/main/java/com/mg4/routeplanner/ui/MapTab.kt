package com.mg4.routeplanner.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.EvStation
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TripOrigin
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.data.toCharger
import com.mg4.routeplanner.route.PlanResult

private const val OSM_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private const val SRC_START = "pt-start"
private const val SRC_DEST = "pt-dest"
private const val SRC_STOPS = "pt-stops"
private const val SRC_ROUTE = "route"
private const val SRC_MY_LOC = "pt-my-loc"
private const val SRC_CHARGERS = "pt-chargers"
private const val SRC_CAR = "pt-car"
private const val SRC_PIN_START = "pt-pin-start-src"
private const val SRC_PIN_DEST = "pt-pin-dest-src"

/** pin taps show the charger popup only at street-level zoom */
private const val CHARGER_POPUP_MIN_ZOOM = 14.0

/** stops drawer under the search bar: max list height before it scrolls */
private val STOPS_DRAWER_LIST_MAX_HEIGHT = 220.dp

/**
 * OSM map tab: tap/long-press to place start/destination, drag markers,
 * plan button, route overlay, current-location dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapTab(vm: PlanViewModel) {
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context)
    }
    val sheetState = remember {
        androidx.compose.material3.SheetState(
            skipPartiallyExpanded = false,
            density = density,
            initialValue = androidx.compose.material3.SheetValue.PartiallyExpanded,
            confirmValueChange = { true },
            skipHiddenState = true,
        )
    }
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)
    val state by vm.state.collectAsState()
    // drives recomposition when live OBD readings arrive (live SoC pill)
    val obdReadings by com.mg4.routeplanner.obd.ObdState.readings.collectAsState()
    var pickMode by remember { mutableStateOf(PickMode.DESTINATION) }
    var maplibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var plan by remember { mutableStateOf<PlanResult?>(RouteState.plan) }
    var myLoc by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var startMarker by remember { mutableStateOf<Marker?>(null) }
    var destMarker by remember { mutableStateOf<Marker?>(null) }
    var dragTarget by remember { mutableStateOf<String?>(null) }
    var showChargers by remember { mutableStateOf(true) }
    var lastRenderState by remember { mutableStateOf<Triple<Double, Double, Double>?>(null) }
    var chargerPopup by remember { mutableStateOf<Pair<ChargerInfo, androidx.compose.ui.geometry.Offset>?>(null) }
    var stopsDrawerOpen by remember { mutableStateOf(false) }
    var topUiHeightPx by remember { mutableStateOf(0) }
    val chargerScope = rememberCoroutineScope()
    val uiScope = rememberCoroutineScope()

    // search
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<com.mg4.routeplanner.data.net.Geocoder.Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var applyAfterPermission by remember { mutableStateOf(false) }
    var populateStartAfterPermission by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }

    fun locateMe() {
        val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager?
        val loc = try {
            lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        } ?: return
        myLoc = loc.latitude to loc.longitude
        maplibreMap?.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(loc.latitude, loc.longitude))
                    .zoom(13.0)
                    .build()
            )
        )
    }

    /** initial camera: my position zoomed out; Europe (centered) if no GPS fix */
    fun initialCameraPosition(context: android.content.Context): Pair<CameraPosition, Pair<Double, Double>?> {
        val loc = try {
            val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager?
            lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        }
        return if (loc != null) {
            val gps = loc.latitude to loc.longitude
            CameraPosition.Builder()
                .target(LatLng(loc.latitude, loc.longitude))
                .zoom(6.0)
                .build() to gps
        } else {
            // Europe view, zoomed out
            CameraPosition.Builder()
                .target(LatLng(50.0, 10.0))
                .zoom(4.0)
                .build() to null
        }
    }

    /** selects "my current location" as start or destination per pick mode */
    fun applyMyLocationToPick() {
        val loc = try {
            val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager?
            val l = lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            l?.let { it.latitude to it.longitude }
        } catch (_: SecurityException) {
            null
        } ?: return
        val lat = String.format(java.util.Locale.US, "%.6f", loc.first)
        val lon = String.format(java.util.Locale.US, "%.6f", loc.second)
        when (pickMode) {
            PickMode.START -> vm.setStart(lat, lon, "My current location")
            PickMode.DESTINATION -> vm.setEnd(lat, lon, "My current location")
        }
        myLoc = loc
        query = ""
        suggestions = emptyList()
        maplibreMap?.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(loc.first, loc.second))
                    .zoom(13.0)
                    .build()
            )
        )
    }

    /** fills the start field with the last known location (startup auto-populate) */
    fun populateStartFromLocation() {
        val loc = try {
            val lm = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager?
            lm?.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm?.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        } ?: return
        val lat = String.format(java.util.Locale.US, "%.6f", loc.latitude)
        val lon = String.format(java.util.Locale.US, "%.6f", loc.longitude)
        vm.setStart(lat, lon, "My current location")
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            locateMe()
            if (applyAfterPermission) {
                applyMyLocationToPick()
                applyAfterPermission = false
            }
            if (populateStartAfterPermission) {
                populateStartAfterPermission = false
                if (state.startLat.isEmpty()) populateStartFromLocation()
            }
        }
    }

    fun refreshChargers(map: MapLibreMap) {
        if (!showChargers) return
        val center = map.cameraPosition.target ?: return
        val zoom = map.cameraPosition.zoom
        if (zoom < 2.5) return
        // no move-gate here: the grid is center-clamped (≤ 12 cells) so any pan
        // can expose uncovered area — the per-point coverage check is the dedupe
        val plan = chargerFetchPlan(map, context).first
        chargerScope.launch {
            val store = com.mg4.routeplanner.data.ChargerStore
            val dao = store.chargerDao
            val coverageDao = store.coverageDao
            val freshCoverage = coverageDao.coverageSince(System.currentTimeMillis() - com.mg4.routeplanner.data.ChargerStore.COVERAGE_FRESHNESS_MS)
            val uncovered = plan.filter { (lat, lon, r) ->
                freshCoverage.none { cov ->
                    com.mg4.routeplanner.data.GeoTools.distanceKm(lat, lon, cov.centerLat, cov.centerLon) <= cov.radiusKm
                }
            }
            android.util.Log.d("Chargers", "plan=${plan.size} uncovered=${uncovered.size} coverage=${freshCoverage.size}")
            val now = System.currentTimeMillis()
            val results = uncovered.map { (lat, lon, r) ->
                async {
                    Triple(lat, lon, r) to try {
                        vm.fetchChargers(lat, lon, r, minPowerKw = 0.0, fastOnly = false, limit = 500)
                    } catch (e: Exception) {
                        android.util.Log.w("Chargers", "fetch failed: ${e.message}")
                        null
                    }
                }
            }.awaitAll()
            var fetchedTotal = 0
            results.forEach { (pt, fetched) ->
                if (fetched != null) {
                    fetchedTotal += fetched.size
                    store.merge(fetched)
                    // tombstones are only safe when one fetch owns the area:
                    // a grid point's box overlaps its neighbors' circles and
                    // would delete chargers those neighbors alone discovered
                    if (plan.size == 1 && fetched.size < 500) {
                        store.tombstoneCircle(fetched.map { it.id }, pt.first, pt.second, pt.third)
                    }
                    // coverage = the ACTUAL reach: a 500-cap fetch may only have
                    // enumerated a fraction of the radius (claimed radius would
                    // mark huge uncovered rings as done)
                    val reach = (fetched.maxOfOrNull {
                        com.mg4.routeplanner.data.GeoTools.distanceKm(pt.first, pt.second, it.latitude, it.longitude)
                    } ?: 0.0).coerceIn(1.0, pt.third)
                    coverageDao.insert(
                        com.mg4.routeplanner.data.CoverageEntity(
                            centerLat = pt.first,
                            centerLon = pt.second,
                            radiusKm = reach,
                            fetchedAt = now,
                            resultCount = fetched.size,
                            exhaustive = fetched.size < 500,
                        )
                    )
                }
            }
            android.util.Log.d("Chargers", "fetched $fetchedTotal chargers db=${dao.count()}")
            // render zoom-appropriate clusters / pins for the visible area
            val camera = map.cameraPosition ?: return@launch
            val center = camera.target ?: return@launch
            val zoom = camera.zoom
            if (zoom < 2.5) return@launch
            val kmPerPx = 360.0 / (512.0 * Math.pow(2.0, zoom)) * 111.32 *
                Math.cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2)
            val wKm = context.resources.displayMetrics.widthPixels * kmPerPx
            val hKm = context.resources.displayMetrics.heightPixels * kmPerPx
            val spanKm = Math.sqrt(wKm * wKm + hKm * hKm)
            // skip when the view barely moved (pan < ~12% of the diagonal)
            val last = lastRenderState
            if (last != null &&
                Math.abs(zoom - last.third) < 0.5 &&
                com.mg4.routeplanner.data.GeoTools.distanceKm(last.first, last.second, center.latitude, center.longitude) < spanKm * 0.12
            ) {
                return@launch
            }
            lastRenderState = Triple(center.latitude, center.longitude, zoom)
            val margin = 0.6
            val latSpan = hKm * (1 + margin) / 111.32
            val lonSpan = wKm * (1 + margin) / (111.32 * Math.cos(Math.toRadians(center.latitude)))
            val lat0 = center.latitude - latSpan / 2
            val lat1 = center.latitude + latSpan / 2
            val lon0 = center.longitude - lonSpan / 2
            val lon1 = center.longitude + lonSpan / 2
            val features = withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (zoom >= CHARGER_POPUP_MIN_ZOOM) {
                    dao.inBounds(lat0, lat1, lon0, lon1).map { it.toCharger().let(::pinFeature) }
                } else {
                    val cellKm = clusterCellKm(zoom)
                    val latStep = cellKm / 111.32
                    val lonStep = cellKm / (111.32 * Math.cos(Math.toRadians(center.latitude)))
                    dao.clusterBy(lat0, lat1, lon0, lon1, latStep, lonStep).map(::clusterFeature)
                }
            }
            android.util.Log.d("Chargers", "render zoom=$zoom features=${features.size}")
            placeChargerFeatures(map, features)
        }
    }

    fun myLocationOrAskPermission(thenApply: Boolean) {
        applyAfterPermission = thenApply
        val granted = try {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
        if (granted) {
            if (thenApply) applyMyLocationToPick() else locateMe()
        } else {
            locationPermissionLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // on app startup, pre-fill the start field with the current location
    LaunchedEffect(Unit) {
        if (state.startLat.isEmpty()) {
            val granted = try {
                androidx.core.content.ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.ACCESS_FINE_LOCATION
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } catch (_: Exception) {
                false
            }
            if (granted) {
                populateStartFromLocation()
            } else {
                populateStartAfterPermission = true
                locationPermissionLauncher.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
    }

    // debounced place search
    LaunchedEffect(query) {
        if (query.length < 3) {
            suggestions = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(500)
        suggestions = runCatching { vm.geocode(query) }.getOrDefault(emptyList())
        searching = false
    }

    fun applyPlace(place: com.mg4.routeplanner.data.net.Geocoder.Place) {
        val lat = String.format(java.util.Locale.US, "%.6f", place.latitude)
        val lon = String.format(java.util.Locale.US, "%.6f", place.longitude)
        // if the OTHER pin is already placed, the preview effect fits the camera
        // to BOTH pins — skip our zoom-to-pin animation (competing camera
        // animations race in MapLibre 11 and freeze mid-flight, pins off-screen)
        val otherPlaced = when (pickMode) {
            PickMode.START -> vm.state.value.endLat.toDoubleOrNull() != null
            PickMode.DESTINATION -> vm.state.value.startLat.toDoubleOrNull() != null
        }
        when (pickMode) {
            PickMode.START -> vm.setStart(lat, lon, place.displayName)
            PickMode.DESTINATION -> vm.setEnd(lat, lon, place.displayName)
        }
        query = ""
        suggestions = emptyList()
        if (!otherPlaced) {
            maplibreMap?.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(place.latitude, place.longitude))
                        .zoom(12.0)
                        .build()
                )
            )
        }
    }

    // plan finished (or was cleared): sync the local plan, open the stops
    // drawer and zoom out so the whole route fits ABRP-style. The camera is
    // budgeted to the map band above the peeked sheet (minus search bar +
    // drawer), so the route stays visible while both are open.
    LaunchedEffect(state.plan) {
        plan = state.plan
        val p = state.plan
        if (p == null) {
            stopsDrawerOpen = false
            return@LaunchedEffect
        }
        val map = maplibreMap ?: return@LaunchedEffect
        stopsDrawerOpen = true
        delay(400) // let the route polyline + drawer render before fitting
        // the user may have cleared/re-planned during the delay — skip the fit
        if (state.plan !== p) return@LaunchedEffect
        // budget the fit to the map area that is ACTUALLY visible: below the
        // top UI (measured) and above the sheet (its live offset — at peek it
        // is 84 dp, more when the user has it dragged up)
        val dm = context.resources.displayMetrics
        val topUiPx = if (topUiHeightPx > 0) topUiHeightPx else (340 * dm.density).toInt()
        // requireOffset() = the sheet's top edge Y in the layout (peek ≈ 84 dp
        // from the bottom, expanded ≈ 0); if the user has the sheet dragged up
        // when the plan lands, still budget for the peeked position — the map
        // area it leaves uncovered is what the fit should target
        val peekTopPx = (mapView.height - 84 * dm.density).toInt()
        val sheetTopPx = maxOf(sheetState.requireOffset().toInt(), peekTopPx)
            .coerceIn(0, mapView.height)
        fitRouteCamera(map, p, context, topUiPx, sheetTopPx, mapView.width, mapView.height)
    }

    // while navigating the OBD service rewrites RouteState.plan live; keep the map in sync
    var navigating by remember { mutableStateOf(RouteState.navigating) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            plan = RouteState.plan
            navigating = RouteState.navigating
        }
    }

    // satnav: the drawer would cover the followed camera area — close it
    LaunchedEffect(navigating) {
        if (navigating) stopsDrawerOpen = false
    }

    // the sheet draws over the map Box: an expanded sheet would cover the
    // drawer's list, so close the drawer when the user drags the sheet up
    LaunchedEffect(sheetState.currentValue) {
        if (sheetState.currentValue == androidx.compose.material3.SheetValue.Expanded) {
            stopsDrawerOpen = false
        }
    }

    // navigating: follow the car (GPS position when live, OBD projection as
    // the bridge when GPS is held or never arrived), zoomed + tilted like a
    // satnav; pauses while the user touches the map
    var followActive by remember { mutableStateOf(false) }
    var userMoved by remember { mutableStateOf(false) }
    var lastGps by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var lastGpsBearing by remember { mutableStateOf(0.0) }
    var navUiTick by remember { mutableStateOf(0) }
    val deviationTrigger = remember { DeviationTrigger() }
    var lastMotionFix by remember { mutableStateOf<Triple<Double, Double, Long>?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            navUiTick++
            val p = plan
            val nav = navigating
            val obdConnected = com.mg4.routeplanner.obd.ObdState.readings.value.connected
            val map = maplibreMap
            if (map == null) continue
            if (!nav || p == null) {
                lastGps = null
                lastMotionFix = null
                deviationTrigger.reset()
                hideCar(map)
                continue
            }
            val nowMs = System.currentTimeMillis()
            val gpsLive = com.mg4.routeplanner.location.NavLocationService.isNavFixLive(
                nowMs, com.mg4.routeplanner.RouteState.navFixTimeMs,
            ) && com.mg4.routeplanner.RouteState.navAccuracyM <= GPS_MAX_ACCURACY_M
            val pos: CarPosition? = run {
                if (gpsLive) {
                    val flat = com.mg4.routeplanner.RouteState.navLat to com.mg4.routeplanner.RouteState.navLon
                    // snap to the corridor for rendering; raw GPS once truly departed
                    val d = distanceToRouteMeters(p.points, flat.first, flat.second)
                    val snapped = nearestRoutePoint(p.points, flat.first, flat.second)
                    val at = if (snapped != null && d != null && d <= GPS_SNAP_M) snapped else flat
                    lastGps?.let { prev ->
                        if (com.mg4.routeplanner.data.GeoTools.distanceKm(
                                prev.first, prev.second, at.first, at.second,
                            ) * 1000.0 >= 5.0
                        ) {
                            lastGpsBearing = bearingDeg(prev.first, prev.second, at.first, at.second)
                        }
                    }
                    lastGps = at
                    CarPosition(at.first, at.second, lastGpsBearing)
                } else {
                    // GPS held or never arrived: frozen last fix, else the OBD
                    // projection bridge (which owns its own hide rule below)
                    lastGps?.let { CarPosition(it.first, it.second, lastGpsBearing) }
                        ?: if (!obdConnected && com.mg4.routeplanner.obd.ObdState.tripKmDriven < 0.5) {
                            null
                        } else {
                            carPositionAtKm(p, com.mg4.routeplanner.obd.ObdState.tripKmDriven)
                        }
                }
            }
            if (pos == null) {
                hideCar(map)
                continue
            }
            // sustained off-route driving re-plans from the GPS fix; any
            // return or standstill restarts the counter (brief pull-offs
            // never fire it)
            val gpsOffM = if (gpsLive) {
                distanceToRouteMeters(p.points, com.mg4.routeplanner.RouteState.navLat, com.mg4.routeplanner.RouteState.navLon)
            } else {
                null
            }
            if (gpsOffM == null) {
                deviationTrigger.reset()
            } else {
                val obdSpeed = com.mg4.routeplanner.obd.ObdState.readings.value.speedKmh
                // moving from the OBD speedometer when connected, else from
                // GPS displacement between fixes (a stationary car never fires)
                val gpsMoving = run {
                    val prev = lastMotionFix
                    lastMotionFix = Triple(
                        com.mg4.routeplanner.RouteState.navLat,
                        com.mg4.routeplanner.RouteState.navLon,
                        nowMs,
                    )
                    prev == null || run {
                        val dtSec = ((nowMs - prev.third) / 1000.0).coerceAtLeast(0.5)
                        com.mg4.routeplanner.data.GeoTools.distanceKm(
                            prev.first, prev.second,
                            com.mg4.routeplanner.RouteState.navLat,
                            com.mg4.routeplanner.RouteState.navLon,
                        ) * 1000.0 / dtSec > 1.5
                    }
                }
                val moving = (obdConnected && obdSpeed != null &&
                    obdSpeed > com.mg4.routeplanner.obd.ObdState.MOVING_SPEED_KMH) || gpsMoving
                if (deviationTrigger.update(gpsOffM > DEVIATION_THRESHOLD_M, moving)) {
                    vm.requestDeviationReplan(
                        com.mg4.routeplanner.RouteState.navLat,
                        com.mg4.routeplanner.RouteState.navLon,
                    )
                }
            }
            placeCar(map, pos)
            if (!userMoved && dragTarget == null) {
                followActive = true
                // target the camera BEHIND the car so the arrow renders in the
                // upper map area — screen center is covered by the bottom sheet
                val zoom = 16.5
                val kmPerPx = 360.0 / (512.0 * Math.pow(2.0, zoom)) * 111.32 *
                    Math.cos(Math.toRadians(pos.latitude)).coerceAtLeast(0.2)
                val offsetKm = context.resources.displayMetrics.heightPixels * 0.12 * kmPerPx
                val back = (pos.bearing + 180.0) % 360.0
                val tLat = pos.latitude + offsetKm / 111.32 * Math.cos(Math.toRadians(back))
                val tLon = pos.longitude +
                    offsetKm / (111.32 * Math.cos(Math.toRadians(pos.latitude))) * Math.sin(Math.toRadians(back))
                map.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder()
                            .target(LatLng(tLat, tLon))
                            .zoom(zoom)
                            .tilt(55.0)
                            .bearing(pos.bearing)
                            .build()
                    ),
                    1200,
                )
            }
        }
    }

    // sync markers with vm state (external edits from Planner tab / locate).
    // markers are created lazily so no phantom marker shows at (0,0)
    LaunchedEffect(state.startLat, state.startLon, maplibreMap) {
        val map = maplibreMap ?: return@LaunchedEffect
        val lat = state.startLat.toDoubleOrNull()
        val sLat = state.startLat.toDoubleOrNull()
        val sLon = state.startLon.toDoubleOrNull()
        val eLat = state.endLat.toDoubleOrNull()
        val eLon = state.endLon.toDoubleOrNull()
        placePins(map, sLat, sLon, eLat, eLon)
        if (lat == null) {
            startMarker?.let { map.removeMarker(it) }
            startMarker = null
            return@LaunchedEffect
        }
        val lon = state.startLon.toDoubleOrNull() ?: return@LaunchedEffect
        if (dragTarget != SRC_START) {
            val marker = startMarker
            if (marker == null) {
                startMarker = map.addMarker(
                    MarkerOptions().position(LatLng(lat, lon)).icon(MarkerIcons(context).start)
                )
            } else {
                marker.setPosition(LatLng(lat, lon))
                map.updateMarker(marker)
            }
        }
    }
    LaunchedEffect(state.endLat, state.endLon, maplibreMap) {
        val map = maplibreMap ?: return@LaunchedEffect
        val lat = state.endLat.toDoubleOrNull()
        val sLat = state.startLat.toDoubleOrNull()
        val sLon = state.startLon.toDoubleOrNull()
        val eLat = state.endLat.toDoubleOrNull()
        val eLon = state.endLon.toDoubleOrNull()
        placePins(map, sLat, sLon, eLat, eLon)
        if (lat == null) {
            destMarker?.let { map.removeMarker(it) }
            destMarker = null
            return@LaunchedEffect
        }
        val lon = state.endLon.toDoubleOrNull() ?: return@LaunchedEffect
        if (dragTarget != SRC_DEST) {
            val marker = destMarker
            if (marker == null) {
                destMarker = map.addMarker(
                    MarkerOptions().position(LatLng(lat, lon)).icon(MarkerIcons(context).dest)
                )
            } else {
                marker.setPosition(LatLng(lat, lon))
                map.updateMarker(marker)
            }
        }
    }

    // ABRP-style preview: once BOTH start and destination are placed (no plan
    // yet), draw a straight-line link between the pins and zoom out so the
    // whole pair fits the visible band. A landed plan replaces the preview;
    // clearing a pin or the plan re-derives it. Never fights the satnav follow.
    LaunchedEffect(state.startLat, state.startLon, state.endLat, state.endLon, state.plan, maplibreMap) {
        val map = maplibreMap ?: return@LaunchedEffect
        if (state.plan != null) return@LaunchedEffect
        val sLat = state.startLat.toDoubleOrNull()
        val sLon = state.startLon.toDoubleOrNull()
        val eLat = state.endLat.toDoubleOrNull()
        val eLon = state.endLon.toDoubleOrNull()
        if (sLat == null || sLon == null || eLat == null || eLon == null) {
            setRouteLine(map, emptyList())
            clearStops(map)
            return@LaunchedEffect
        }
        clearStops(map)
        if (navigating) return@LaunchedEffect
        delay(300) // let the pins + link settle before the fit
        if (state.plan != null) return@LaunchedEffect
        val dm = context.resources.displayMetrics
        val topUiPx = if (topUiHeightPx > 0) topUiHeightPx else (340 * dm.density).toInt()
        val peekTopPx = (mapView.height - 84 * dm.density).toInt()
        val sheetTopPx = maxOf(sheetState.requireOffset().toInt(), peekTopPx)
            .coerceIn(0, mapView.height)
        val fit = computeFitCamera(dm.density.toDouble(), topUiPx, sheetTopPx, mapView.width, mapView.height, listOf(sLat to sLon, eLat to eLon)) ?: return@LaunchedEffect
        // NOTE: on the test A34 (MapLibre 11.13.5) a programmatic camera move
        // can leave the RENDER desynced (~0.3 zoom lower, pins/line not
        // painted) even though cameraPosition is correct — a device bug that
        // also affects the post-plan fit. Everything below is correct; the
        // frame renders fully on other devices.
        map.setCameraPosition(
            CameraPosition.Builder()
                .target(LatLng(fit.latitude, fit.longitude))
                .zoom(fit.zoom)
                .build(),
        )
        setRouteLine(
            map,
            listOf(
                org.maplibre.geojson.Point.fromLngLat(sLon, sLat),
                org.maplibre.geojson.Point.fromLngLat(eLon, eLat),
            )
        )
        placePins(map, sLat, sLon, eLat, eLon)
    }

    DisposableEffect(Unit) {
        mapView.onCreate(null)
        mapView.onStart()
        mapView.getMapAsync { map ->
            map.setStyle(Style.Builder().fromUri(OSM_STYLE_URL)) {
                maplibreMap = map
                installLayers(map)
                // default view: current position zoomed out, or Europe if no fix
                val (camera, gps) = initialCameraPosition(context)
                map.setCameraPosition(camera)
                if (gps != null) myLoc = gps
            }

            // place point on tap / long-press
            map.addOnMapLongClickListener { latLng ->
                val near = markerNear(map, latLng, startMarker, destMarker)
                if (near != null) {
                    // pick up marker: it sticks to camera center while dragging
                    dragTarget = near
                } else {
                    pickPoint(vm, latLng, pickMode)
                }
                true
            }
            map.addOnMapClickListener { latLng ->
                val screen = map.getProjection().toScreenLocation(latLng)
                val f = runCatching {
                    map.queryRenderedFeatures(screen, "pt-chargers-clusters", "pt-chargers-cluster-label", "pt-chargers-pins")
                }.getOrDefault(emptyList()).firstOrNull()
                if (f != null && f.hasProperty("count")) {
                    // cluster tap: zoom into it (finer cells / pins appear)
                    val pt = f.geometry() as? org.maplibre.geojson.Point
                    val target = if (pt != null) LatLng(pt.latitude(), pt.longitude()) else latLng
                    map.animateCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(target)
                                .zoom((map.cameraPosition.zoom + 2.0).coerceAtMost(16.0))
                                .build()
                        )
                    )
                } else if (f != null) {
                    // pin tap: popup only when REALLY zoomed in — below the
                    // threshold a pin tap does nothing
                    if (map.cameraPosition.zoom >= CHARGER_POPUP_MIN_ZOOM) {
                        val info = chargerInfoFrom(f, latLng)
                        val pos = map.getProjection().toScreenLocation(LatLng(info.latitude, info.longitude))
                        chargerPopup = info to androidx.compose.ui.geometry.Offset(pos.x.toFloat(), pos.y.toFloat())
                    } else {
                        chargerPopup = null
                    }
                } else {
                    chargerPopup = null
                    if (markerNear(map, latLng, startMarker, destMarker) == null) {
                        pickPoint(vm, latLng, pickMode)
                    }
                }
                true
            }

            // drag: marker follows camera center; commit on camera idle
            map.addOnCameraMoveListener {
                chargerPopup = null
                if (!followActive && dragTarget == null) userMoved = true
                val t = dragTarget ?: return@addOnCameraMoveListener
                val center = map.cameraPosition.target ?: return@addOnCameraMoveListener
                when (t) {
                    SRC_START -> startMarker?.setPosition(center)
                    SRC_DEST -> destMarker?.setPosition(center)
                }
            }
            map.addOnCameraIdleListener {
                followActive = false
                userMoved = false
                refreshChargers(map)
                val t = dragTarget ?: return@addOnCameraIdleListener
                val center = map.cameraPosition.target ?: return@addOnCameraIdleListener
                when (t) {
                    SRC_START -> vm.setStart(String.format(java.util.Locale.US, "%.6f", center.latitude), String.format(java.util.Locale.US, "%.6f", center.longitude))
                    SRC_DEST -> vm.setEnd(String.format(java.util.Locale.US, "%.6f", center.latitude), String.format(java.util.Locale.US, "%.6f", center.longitude))
                }
                dragTarget = null
            }
        }
        onDispose {
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    BottomSheetScaffold(
        scaffoldState = scaffoldState,
        sheetPeekHeight = 84.dp,
        sheetContainerColor = MaterialTheme.colorScheme.surface,
        content = {
        Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
            update = { it.onResume() },
        )

        maplibreMap?.let { map ->
            MapOverlayUpdater(map = map, plan = plan, myLoc = myLoc)
        }

        // search bar + suggestions + stops drawer (top); while navigating the
        // search UI steps aside for the driving card (R8)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(12.dp)
                .onSizeChanged { topUiHeightPx = it.height },
        ) {
            if (navigating && plan != null) {
                key(navUiTick) {
                    NavDrivingCard(plan = plan!!)
                }
            } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(if (pickMode == PickMode.START) "Search start location…" else "Search destination…") },
                singleLine = true,
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { searchFocused = it.isFocused },
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                ),
            )
            if (searching) {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp,
                    )
                    Text("Searching…", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (searchFocused) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { myLocationOrAskPermission(thenApply = true) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Filled.MyLocation,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                "My current location",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        suggestions.forEach { place ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { applyPlace(place) }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Place,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    place.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
            }
            } // end search UI; navigating shows NavDrivingCard instead
            // stops drawer: slides down from under the search bar; closing it
            // expands the bottom sheet so the plan summary is revealed
            AnimatedVisibility(
                visible = stopsDrawerOpen && plan != null,
                enter = expandVertically(animationSpec = tween(250), expandFrom = Alignment.Top) + fadeIn(tween(250)),
                exit = shrinkVertically(animationSpec = tween(200)) + fadeOut(tween(200)),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                plan?.let { p ->
                    StopsDrawer(
                        stops = p.stops,
                        onClose = {
                            stopsDrawerOpen = false
                            uiScope.launch {
                                runCatching { sheetState.expand() }
                            }
                        },
                        fallbackNotice = com.mg4.routeplanner.data.RoadModeStore.notice(
                            p.requestedRoadMode,
                            p.usedRoadMode,
                        ),
                    )
                }
            }
        }

        // keep the map FABs clear of the stops drawer while it is open. The
        // drawer is pushed down by the suggestion card when the search field is
        // still focused, so measure the whole top column (search + suggestions
        // + drawer), not just the drawer card: FAB top = 88 dp, column bottom =
        // 12 dp + column height, 8 dp gap => offset = height - 68 dp.
        val stopsDrawerOffset = if (stopsDrawerOpen && plan != null) {
            val h = with(LocalDensity.current) { topUiHeightPx.toDp() }
            if (h > 68.dp) h - 68.dp else 0.dp
        } else {
            0.dp
        }

        // while navigating the map belongs to driving: no charger toggle, and
        // the location button becomes a re-center control visible only while
        // paused (a persistent paused indicator lives on the driving card)
        if (navigating && userMoved) {
            FloatingActionButton(
                onClick = { userMoved = false },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .padding(top = 72.dp + stopsDrawerOffset),
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = "Re-center on car")
            }
        } else if (!navigating) {
        FloatingActionButton(
            onClick = { myLocationOrAskPermission(thenApply = false) },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .padding(top = 72.dp + stopsDrawerOffset),
        ) {
            Icon(Icons.Filled.MyLocation, contentDescription = "My location")
        }

        SmallFloatingActionButton(
            onClick = {
                showChargers = !showChargers
                chargerPopup = null
                if (showChargers) {
                    // coverage check in refreshChargers skips already-fetched cells
                    maplibreMap?.let { refreshChargers(it) }
                } else {
                    lastRenderState = null
                    chargerScope.launch {
                        placeChargerFeatures(maplibreMap ?: return@launch, emptyList())
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .padding(top = 140.dp + stopsDrawerOffset),
            containerColor = if (showChargers) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (showChargers) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ) {
            Icon(Icons.Filled.EvStation, contentDescription = "Toggle chargers")
        }
        } // end non-navigating FABs; navigating hides both except re-center

        // charger popup card, anchored just above the tapped pin
        val popup = chargerPopup
        if (popup != null) {
            var cardSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
            val screenW = context.resources.displayMetrics.widthPixels
            ChargerPopupCard(
                info = popup.first,
                onClose = { chargerPopup = null },
                onNavigate = {
                    vm.setEnd(
                        String.format(java.util.Locale.US, "%.6f", popup.first.latitude),
                        String.format(java.util.Locale.US, "%.6f", popup.first.longitude),
                        popup.first.name,
                    )
                    chargerPopup = null
                    pickMode = PickMode.START
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .onSizeChanged { cardSize = it }
                    .offset {
                        androidx.compose.ui.unit.IntOffset(
                            (popup.second.x - cardSize.width / 2f).roundToInt()
                                .coerceIn(8, (screenW - cardSize.width - 8).coerceAtLeast(8)),
                            (popup.second.y - cardSize.height - (12.dp.roundToPx())).coerceAtLeast(8f).roundToInt(),
                        )
                    },
            )
        }

            }
        },
        sheetContent = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp))
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp),
                ) {
                    Button(
                        onClick = vm::plan,
                        enabled = !state.busy && !navigating,
                        colors = if (state.busy) {
                            ButtonDefaults.buttonColors(
                                disabledContainerColor = MaterialTheme.colorScheme.primary,
                                disabledContentColor = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (state.busy) {
                            androidx.compose.foundation.layout.Spacer(Modifier.width(16.dp))
                            Text(
                                state.progress.ifEmpty { "Planning route…" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f),
                            )
                            androidx.compose.foundation.layout.Spacer(Modifier.width(16.dp))
                        } else {
                            Icon(
                                Icons.Filled.Route,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                            Text("Plan route", maxLines = 1)
                        }
                    }
                    if (state.busy) {
                        LinearProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            trackColor = androidx.compose.ui.graphics.Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 24.dp),
                        )
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                FilterChip(
                    selected = pickMode == PickMode.START,
                    onClick = { pickMode = PickMode.START },
                    label = {
                        Text(
                            state.startLabel.ifEmpty { "Start" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.TripOrigin,
                            contentDescription = null,
                            tint = if (pickMode == PickMode.START) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    modifier = Modifier.weight(1f).height(36.dp),
                )
                OutlinedButton(
                    onClick = { vm.swapStartEnd() },
                    modifier = Modifier.height(36.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Icon(
                        Icons.Filled.SwapVert,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                    Text("Swap", maxLines = 1)
                }
                FilterChip(
                    selected = pickMode == PickMode.DESTINATION,
                    onClick = { pickMode = PickMode.DESTINATION },
                    label = {
                        Text(
                            state.endLabel.ifEmpty { "Destination" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Place,
                            contentDescription = null,
                            tint = if (pickMode == PickMode.DESTINATION) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    modifier = Modifier.weight(1f).height(36.dp),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                // road-type routing mode; changing it clears the plan (R3)
                com.mg4.routeplanner.route.RoadMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.roadMode == mode,
                        onClick = { vm.setRoadMode(mode) },
                        enabled = !navigating && !state.busy,
                        label = {
                            Text(
                                com.mg4.routeplanner.data.RoadModeStore.label(mode),
                                maxLines = 1,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        },
                        modifier = Modifier.weight(1f).height(36.dp),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                // start SoC — live OBD value takes priority when fresh
                Icon(
                    Icons.Filled.BatteryFull,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Slider(
                    value = state.startSoc,
                    onValueChange = vm::setStartSoc,
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.05f..1f,
                    modifier = Modifier.weight(1f),
                )
                val liveSoc = com.mg4.routeplanner.obd.ObdState.liveSocFraction()
                if (liveSoc != null) {
                    SoCValuePill("${(liveSoc * 100).toInt()}% LIVE", live = true)
                } else {
                    SoCValuePill("${(state.startSoc * 100).toInt()}%")
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    Icons.Filled.ElectricBolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "Max",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(84.dp),
                )
                Slider(
                    value = state.maxChargeSoc,
                    onValueChange = { vm.setMaxChargeSoc(it) },
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.5f..0.95f,
                    modifier = Modifier.weight(1f),
                )
                SoCValuePill("${(state.maxChargeSoc * 100).toInt()}%")
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    Icons.Filled.EvStation,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "Charger min",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(84.dp),
                )
                Slider(
                    value = state.chargerArrivalSoc,
                    onValueChange = { vm.setChargerArrivalSoc(it) },
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.0f..0.30f,
                    modifier = Modifier.weight(1f),
                )
                SoCValuePill("${(state.chargerArrivalSoc * 100).toInt()}%")
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    Icons.Filled.Flag,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "Destination",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(84.dp),
                )
                Slider(
                    value = state.arrivalBufferSoc,
                    onValueChange = { vm.setArrivalBufferSoc(it) },
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.0f..0.30f,
                    modifier = Modifier.weight(1f),
                )
                SoCValuePill("${(state.arrivalBufferSoc * 100).toInt()}%")
            }
            if (plan != null) {
                if (!navigating) {
                    Button(
                        onClick = {
                            vm.startNavigation()
                            navigating = true
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Icon(
                            Icons.Filled.Navigation,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                        Text("Start navigation", maxLines = 1)
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                            )
                            Text(
                                "Navigating",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                vm.stopNavigation()
                                navigating = false
                            },
                            modifier = Modifier.height(36.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                        ) {
                            Icon(
                                Icons.Filled.StopCircle,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                            Text("Stop", maxLines = 1)
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        vm.setStart("", "")
                        vm.setEnd("", "")
                    },
                    modifier = Modifier.fillMaxWidth().height(32.dp),
                ) { Text("Clear route", maxLines = 1) }
            }
            Text(
                buildString {
                    append("Start: ")
                    append(state.startLabel.ifEmpty { state.startLat.ifEmpty { "—" } })
                    append("  ·  Dest: ")
                    append(state.endLabel.ifEmpty { state.endLat.ifEmpty { "—" } })
                },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
            )
            plan?.let { p ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Filled.Route,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                "%.0f km · %.0f min · arrive %.0f%% SoC · ETA %s".format(
                                    p.distanceKm,
                                    p.durationMinutes,
                                    p.arrivalSoc * 100,
                                    java.time.LocalTime.now()
                                        .plusMinutes(p.durationMinutes.toLong())
                                        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
                state.error?.let { err ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun pickPoint(vm: PlanViewModel, latLng: LatLng, mode: PickMode) {
    when (mode) {
        PickMode.START -> vm.setStart(String.format(java.util.Locale.US, "%.6f", latLng.latitude), String.format(java.util.Locale.US, "%.6f", latLng.longitude))
        PickMode.DESTINATION -> vm.setEnd(String.format(java.util.Locale.US, "%.6f", latLng.latitude), String.format(java.util.Locale.US, "%.6f", latLng.longitude))
    }
}

/** charger popup card, anchored to the tapped pin (shown only when zoomed in) */
@Composable
private fun ChargerPopupCard(
    info: ChargerInfo,
    onClose: () -> Unit,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.width(280.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.EvStation,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Text(
                    info.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", modifier = Modifier.size(16.dp))
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        "${info.powerKw.toInt()} kW",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(info.connector, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = onNavigate,
                modifier = Modifier.fillMaxWidth().height(36.dp),
            ) {
                Icon(
                    Icons.Filled.Place,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                Text("Set as destination", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

enum class PickMode { START, DESTINATION }

/** small rounded pill showing a SoC value next to a slider; [live] = live OBD reading */
@Composable
private fun SoCValuePill(text: String, live: Boolean = false) {
    Surface(
        color = if (live) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (live) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** arrival-SoC badge: green (safe) / amber (tight) / red (below buffer) */
@Composable
private fun SoCBadge(soc: Double) {
    val (bg, fg) = when {
        soc >= 0.20 -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        soc >= 0.10 -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(color = bg, shape = RoundedCornerShape(8.dp)) {
        Text(
            "${(soc * 100).toInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * Planned charging stops in a drawer that slides down from the top of the
 * map, under the search bar (the bottom sheet no longer lists them).
 */

/**
 * Driving status card shown at the top while navigating (R7): live ETA,
 * remaining distance, next stop, GPS state, and re-plan state. The caller
 * re-composes it on the follow tick so the ETA counts down while driving.
 */
@Composable
private fun NavDrivingCard(plan: PlanResult) {
    val drivenKm = com.mg4.routeplanner.obd.ObdState.tripKmDriven
    val remainingKm = (plan.distanceKm - drivenKm).coerceAtLeast(0.0)
    val remainingMin = if (plan.distanceKm > 0) {
        plan.durationMinutes * remainingKm / plan.distanceKm
    } else {
        plan.durationMinutes
    }
    val eta = android.text.format.DateFormat.getTimeFormat(LocalContext.current)
        .format(java.util.Date(System.currentTimeMillis() + (remainingMin * 60_000).toLong()))
    val nextStop = plan.stops.firstOrNull { it.distanceFromStartKm > drivenKm }
    val nowMs = System.currentTimeMillis()
    val everFix = com.mg4.routeplanner.RouteState.navFixTimeMs > 0
    val gpsLive = com.mg4.routeplanner.location.NavLocationService.isNavFixLive(
        nowMs, com.mg4.routeplanner.RouteState.navFixTimeMs,
    )
    val replanStatus = com.mg4.routeplanner.RouteState.navReplanStatus
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "ETA $eta · ${remainingKm.toInt()} km left",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Text(
                    "${(plan.arrivalSoc * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                nextStop?.let { "Next: ${it.name} · charge ${it.chargeMinutes.toInt()} min" }
                    ?: "Direct route · no charging stops",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            val status: Pair<String, Boolean>? = when {
                replanStatus == "active" -> "Re-planning route…" to false
                replanStatus.startsWith("failed-") ->
                    "Re-plan failed (${replanStatus.removePrefix("failed-")}) — keeping current route" to true
                !everFix -> "Waiting for GPS fix…" to false
                !gpsLive -> "GPS signal held · showing last position" to false
                else -> null
            }
            if (status != null) {
                val (text, isError) = status
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    },
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = text
                        },
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun StopsDrawer(
    stops: List<com.mg4.routeplanner.route.ChargingStop>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    fallbackNotice: String? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp),
            ) {
                Icon(
                    Icons.Filled.EvStation,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Charging stops (${stops.size})",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close stops", modifier = Modifier.size(16.dp))
                }
            }
            if (fallbackNotice != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .background(
                            MaterialTheme.colorScheme.errorContainer,
                            MaterialTheme.shapes.small,
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        fallbackNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (stops.isEmpty()) {
                Text(
                    "No charging stops needed",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = STOPS_DRAWER_LIST_MAX_HEIGHT)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stops.forEach { stop ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    stop.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "at ${stop.distanceFromStartKm.toInt()} km · charge ${stop.chargeMinutes.toInt()} min",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            SoCBadge(stop.arrivalSoc)
                        }
                    }
                }
            }
        }
    }
}

private fun markerNear(
    map: MapLibreMap,
    latLng: LatLng,
    start: Marker?,
    dest: Marker?,
): String? {
    val screen = map.getProjection().toScreenLocation(latLng)
    val candidates = listOfNotNull(
        start?.let { it to SRC_START },
        dest?.let { it to SRC_DEST },
    )
    for ((marker, id) in candidates) {
        val m = map.getProjection().toScreenLocation(marker.position)
        val dx = screen.x - m.x
        val dy = screen.y - m.y
        if (dx * dx + dy * dy < 60f * 60f) return id
    }
    return null
}

/** classic teardrop pins: blue = start, red = destination (tip at bottom = map point) */
private fun pinBitmap(fillColor: Int): Bitmap {
    val w = 44
    val h = 52
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    // circle head + triangle tail
    val cx = w / 2f
    val cy = 16f
    val r = 15f
    val tail = android.graphics.Path().apply {
        moveTo(cx, h - 1f)
        lineTo(cx - 10f, cy + r - 2f)
        lineTo(cx + 10f, cy + r - 2f)
        close()
    }
    val head = android.graphics.Path().apply {
        addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
    }
    val outline = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    c.drawPath(tail, outline)
    c.drawPath(head, outline)
    c.drawPath(tail, Paint().apply { color = fillColor; style = Paint.Style.FILL })
    c.drawPath(head, Paint().apply { color = fillColor; style = Paint.Style.FILL })
    // inner dot
    c.drawCircle(cx, cy, r * 0.42f, Paint().apply { color = Color.WHITE; style = Paint.Style.FILL })
    return bmp
}

/** classic teardrop pins: blue = start, red = destination (tip at bottom = map point) */
private class MarkerIcons(context: android.content.Context) {
    val start: org.maplibre.android.annotations.Icon
    val dest: org.maplibre.android.annotations.Icon

    init {
        fun make(fillColor: Int): org.maplibre.android.annotations.Icon =
            IconFactory.getInstance(context).fromBitmap(pinBitmap(fillColor))
        start = make(Color.rgb(33, 150, 243))     // blue
        dest = make(Color.rgb(234, 67, 53))       // red
    }
}

/**
 * Start/destination pins rendered as STYLE SYMBOL LAYERS (like the charger
 * pins) in addition to the classic Marker annotations. MapLibre 11 on this
 * device stops rendering Marker annotations after ANY programmatic camera
 * move (they survive gestures but vanish after animateCamera/moveCamera/
 * setStyle — annotations=2 but nothing draws). Symbol layers re-apply cleanly
 * after a style reload, so the pins stay visible through the preview fit.
 */
private fun placePins(
    map: MapLibreMap,
    startLat: Double?,
    startLon: Double?,
    endLat: Double?,
    endLon: Double?,
) {
    val style = map.style ?: return
    val startSrc = style.getSourceAs<GeoJsonSource>(SRC_PIN_START)
    if (startSrc != null) {
        startSrc.setGeoJson(
            if (startLat != null && startLon != null) {
                FeatureCollection.fromFeatures(
                    listOf(Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(startLon, startLat)))
                )
            } else {
                FeatureCollection.fromFeatures(listOf())
            }
        )
    }
    val destSrc = style.getSourceAs<GeoJsonSource>(SRC_PIN_DEST)
    if (destSrc != null) {
        destSrc.setGeoJson(
            if (endLat != null && endLon != null) {
                FeatureCollection.fromFeatures(
                    listOf(Feature.fromGeometry(org.maplibre.geojson.Point.fromLngLat(endLon, endLat)))
                )
            } else {
                FeatureCollection.fromFeatures(listOf())
            }
        )
    }
}

@Composable
private fun MapOverlayUpdater(
    map: MapLibreMap,
    plan: PlanResult?,
    myLoc: Pair<Double, Double>?,
) {
    // live projections replace the PlanResult wrapper every poll but PRESERVE
    // the points instance — only redraw when the geometry actually changed
    var lastPoints by remember { mutableStateOf<List<com.mg4.routeplanner.route.RoutePoint>?>(null) }
    LaunchedEffect(plan) {
        val pts = plan?.points
        if (pts === lastPoints) return@LaunchedEffect
        lastPoints = pts
        // only DRAW here — never clear on a null plan, the start/destination
        // preview effect owns the empty-route source (straight line or empty)
        if (pts != null) drawRoute(map, plan)
    }
    LaunchedEffect(myLoc) {
        if (myLoc != null) {
            placeCircle(map, SRC_MY_LOC, myLoc!!.first, myLoc!!.second)
        }
    }
}

private fun installLayers(map: MapLibreMap) {
    val style = map.style ?: return
    // charging stops + current location as circles
    listOf(
        SRC_STOPS to Color.rgb(52, 168, 83),
        SRC_MY_LOC to Color.rgb(33, 150, 243),
    ).forEach { (id, color) ->
        style.addSource(GeoJsonSource(id, FeatureCollection.fromFeatures(listOf())))
        style.addLayer(
            CircleLayer(id, id).withProperties(
                PropertyFactory.circleColor(color),
                PropertyFactory.circleRadius(if (id == SRC_MY_LOC) 8f else 10f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(if (id == SRC_MY_LOC) 4f else 3f),
            )
        )
    }
    // chargers: SQL-computed clusters (features carry "count"/"label") below
    // street zoom, individual pins at >= CHARGER_POPUP_MIN_ZOOM — ONE source.
    // Layer filters must stay simple: `not(has(...))` and missing textFont both
    // silently kill the whole source's rendering in MapLibre 11
    style.addSource(GeoJsonSource(SRC_CHARGERS, FeatureCollection.fromFeatures(listOf())))
    style.addLayer(
        CircleLayer("pt-chargers-clusters", SRC_CHARGERS)
            .withFilter(Expression.has("count"))
            .withProperties(
                PropertyFactory.circleColor(Color.rgb(0, 150, 136)),
                PropertyFactory.circleRadius(18f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2f),
            )
    )
    style.addLayer(
        SymbolLayer("pt-chargers-cluster-label", SRC_CHARGERS)
            .withFilter(Expression.has("count"))
            .withProperties(
                PropertyFactory.textField(Expression.get("label")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor(Color.WHITE),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textIgnorePlacement(true),
            )
    )
    style.addImage("charger-pin", chargerPinBitmap())
    style.addLayer(
        SymbolLayer("pt-chargers-pins", SRC_CHARGERS)
            .withFilter(Expression.gte(Expression.zoom(), Expression.literal(CHARGER_POPUP_MIN_ZOOM.toFloat())))
            .withProperties(
                PropertyFactory.iconImage("charger-pin"),
                PropertyFactory.iconSize(1.15f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
    )
    style.addSource(GeoJsonSource(SRC_ROUTE, FeatureCollection.fromFeatures(listOf())))
    style.addLayer(
        LineLayer(SRC_ROUTE, SRC_ROUTE).withProperties(
            PropertyFactory.lineColor(Color.rgb(66, 133, 244)),
            PropertyFactory.lineWidth(6f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
    )
    // start/destination pins as circle layers — reliable across camera moves and
    // style reloads (Marker annotations AND iconImage SymbolLayers stop
    // rendering after any programmatic camera move on this device; only
    // Circle/Line layers keep drawing). One UNFILTERED source per pin.
    style.addSource(GeoJsonSource(SRC_PIN_START, FeatureCollection.fromFeatures(listOf())))
    style.addLayer(
        CircleLayer("pt-pin-start", SRC_PIN_START).withProperties(
            PropertyFactory.circleColor(Color.rgb(33, 150, 243)),
            PropertyFactory.circleRadius(13f),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(3f),
        )
    )
    style.addSource(GeoJsonSource(SRC_PIN_DEST, FeatureCollection.fromFeatures(listOf())))
    style.addLayer(
        CircleLayer("pt-pin-dest", SRC_PIN_DEST).withProperties(
            PropertyFactory.circleColor(Color.rgb(234, 67, 53)),
            PropertyFactory.circleRadius(13f),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(3f),
        )
    )
    // navigating car arrow (rotated to the route bearing)
    style.addImage("car-arrow", carArrowBitmap())
    style.addSource(GeoJsonSource(SRC_CAR, FeatureCollection.fromFeatures(listOf())))
    style.addLayer(
        SymbolLayer("pt-car", SRC_CAR).withProperties(
            PropertyFactory.iconImage("car-arrow"),
            PropertyFactory.iconSize(1.1f),
            PropertyFactory.iconRotate(Expression.get("bearing")),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
    )
}

private fun placeChargerFeatures(map: MapLibreMap, features: List<Feature>) {
    val source = map.style?.getSourceAs<GeoJsonSource>(SRC_CHARGERS) ?: return
    source.setGeoJson(FeatureCollection.fromFeatures(features))
}

private fun pinFeature(c: com.mg4.routeplanner.data.net.OcmClient.Charger): Feature =
    Feature.fromGeometry(Point.fromLngLat(c.longitude, c.latitude))
        .apply {
            addStringProperty("name", c.name)
            addNumberProperty("power", c.powerKw)
            addStringProperty("connector", c.connector)
        }

private fun clusterFeature(c: com.mg4.routeplanner.data.ChargerCluster): Feature =
    Feature.fromGeometry(Point.fromLngLat(c.lon, c.lat))
        .apply {
            addNumberProperty("count", c.n.toDouble())
            addStringProperty("label", clusterLabel(c.n))
        }

/** teal teardrop pin with a lightning bolt, registered as "charger-pin" */
private fun chargerPinBitmap(): Bitmap {
    val w = 44
    val h = 52
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = w / 2f
    val cy = 16f
    val r = 15f
    val head = android.graphics.Path().apply {
        addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
    }
    val tail = android.graphics.Path().apply {
        moveTo(cx, h - 1f)
        lineTo(cx - 10f, cy + r - 2f)
        lineTo(cx + 10f, cy + r - 2f)
        close()
    }
    val outline = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    c.drawPath(tail, outline)
    c.drawPath(head, outline)
    val fill = Paint().apply { color = Color.rgb(0, 150, 136); style = Paint.Style.FILL }
    c.drawPath(tail, fill)
    c.drawPath(head, fill)
    // lightning bolt (white)
    val bolt = android.graphics.Path().apply {
        moveTo(cx + 3f, cy - r * 0.8f)
        lineTo(cx - 5f, cy + r * 0.15f)
        lineTo(cx - 0.5f, cy + r * 0.15f)
        lineTo(cx - 3f, cy + r * 0.8f)
        lineTo(cx + 5f, cy - r * 0.2f)
        lineTo(cx + 0.5f, cy - r * 0.2f)
        close()
    }
    c.drawPath(bolt, Paint().apply { color = Color.WHITE; style = Paint.Style.FILL })
    return bmp
}

private fun chargerInfoFrom(f: Feature, latLng: LatLng): ChargerInfo {
    val name = f.getStringProperty("name") ?: "Charger"
    val power = (f.getNumberProperty("power") ?: 0.0).toDouble()
    val connector = f.getStringProperty("connector") ?: ""
    return ChargerInfo(
        name = name,
        powerKw = power,
        connector = connector,
        latitude = (f.geometry() as? org.maplibre.geojson.Point)?.latitude() ?: latLng.latitude,
        longitude = (f.geometry() as? org.maplibre.geojson.Point)?.longitude() ?: latLng.longitude,
    )
}

data class ChargerInfo(
    val name: String,
    val powerKw: Double,
    val connector: String,
    val latitude: Double,
    val longitude: Double,
)

private fun placeCircle(map: MapLibreMap, sourceId: String, lat: Double, lon: Double) {
    val source = map.style?.getSourceAs<GeoJsonSource>(sourceId) ?: return
    source.setGeoJson(FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(Point.fromLngLat(lon, lat)))))
}

private fun placeCar(map: MapLibreMap, pos: CarPosition) {
    val source = map.style?.getSourceAs<GeoJsonSource>(SRC_CAR) ?: return
    source.setGeoJson(
        FeatureCollection.fromFeatures(
            listOf(
                Feature.fromGeometry(Point.fromLngLat(pos.longitude, pos.latitude))
                    .apply { addNumberProperty("bearing", pos.bearing) }
            )
        )
    )
}

private fun hideCar(map: MapLibreMap) {
    val source = map.style?.getSourceAs<GeoJsonSource>(SRC_CAR) ?: return
    source.setGeoJson(FeatureCollection.fromFeatures(listOf()))
}

/** satnav-style car arrow pointing up (bearing 0 = north; rotated via icon-rotate) */
private fun carArrowBitmap(): Bitmap {
    val w = 44
    val h = 52
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val cx = w / 2f
    val cy = 16f
    val r = 14f
    // teardrop pointing up: circle head + triangle tail
    val head = android.graphics.Path().apply {
        addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
    }
    val tail = android.graphics.Path().apply {
        moveTo(cx, h - 1f)
        lineTo(cx - 9f, cy + r - 2f)
        lineTo(cx + 9f, cy + r - 2f)
        close()
    }
    val outline = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    c.drawPath(tail, outline)
    c.drawPath(head, outline)
    c.drawPath(tail, Paint().apply { color = Color.rgb(33, 150, 243); style = Paint.Style.FILL })
    c.drawPath(head, Paint().apply { color = Color.rgb(33, 150, 243); style = Paint.Style.FILL })
    // direction chevron (white)
    val chevron = Paint().apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3.5f; strokeCap = Paint.Cap.ROUND }
    c.drawLine(cx, cy - r * 0.35f, cx - r * 0.45f, cy + r * 0.25f, chevron)
    c.drawLine(cx, cy - r * 0.35f, cx + r * 0.45f, cy + r * 0.25f, chevron)
    return bmp
}

private fun setRouteLine(map: MapLibreMap, coords: List<org.maplibre.geojson.Point>) {
    val style = map.style ?: return
    style.getSourceAs<GeoJsonSource>(SRC_ROUTE)?.setGeoJson(
        FeatureCollection.fromFeatures(
            listOf(Feature.fromGeometry(LineString.fromLngLats(coords)))
        )
    )
}

private fun clearStops(map: MapLibreMap) {
    map.style?.getSourceAs<GeoJsonSource>(SRC_STOPS)
        ?.setGeoJson(FeatureCollection.fromFeatures(listOf()))
}

private fun drawRoute(map: MapLibreMap, plan: PlanResult?) {
    val style = map.style ?: return
    val stopsSource = style.getSourceAs<GeoJsonSource>(SRC_STOPS) ?: return

    if (plan == null || plan.points.size < 2) {
        setRouteLine(map, emptyList())
        stopsSource.setGeoJson(FeatureCollection.fromFeatures(listOf()))
        return
    }
    setRouteLine(map, plan.points.map { Point.fromLngLat(it.longitude, it.latitude) })
    stopsSource.setGeoJson(
        FeatureCollection.fromFeatures(
            plan.stops.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }
        )
    )
}

/**
 * ABRP-style fit: zoom so the WHOLE route (with a margin) is visible in the
 * map band that stays uncovered after the plan finishes — between the bottom
 * of the top UI (search bar + stops drawer, [topUiPx]) and the top of the
 * bottom sheet ([sheetTopPx]). The old fit budgeted both axes to 1900 px and
 * ignored the sheet, so parts of the route were always cut off.
 */
private fun fitRouteCamera(
    map: MapLibreMap,
    plan: PlanResult,
    context: android.content.Context,
    topUiPx: Int,
    sheetTopPx: Int,
    mapWidthPx: Int,
    mapHeightPx: Int,
) {
    val fit = computeFitCamera(
        context.resources.displayMetrics.density.toDouble(),
        topUiPx, sheetTopPx, mapWidthPx, mapHeightPx,
        plan.points.map { it.latitude to it.longitude },
    ) ?: return
    // setCameraPosition (not animateCamera): the no-duration flyTo lands
    // ~0.6 zoom short of the target on this device even though cameraPosition
    // reports it, so the fitted trail ends up smaller/lower than the band.
    // The synchronous setter renders exactly.
    map.setCameraPosition(
        CameraPosition.Builder()
            .target(LatLng(fit.latitude, fit.longitude))
            .zoom(fit.zoom)
            .build(),
    )
}

/**
 * Grid of OCM fetch points covering the whole visible map. The OCM v3 API
 * ignores the distance param in dense areas — it always returns the N nearest
 * chargers (limit honored, e.g. 500 within ~30 km at Lurate). So a single
 * center fetch only ever fills a small chunk of the screen; a grid of
 * 30 km-radius points spaced 42 km covers it. Country-scale zooms fall back
 * to one wide fetch (≤ 12 cells guard).
 */
private fun chargerFetchPlan(
    map: MapLibreMap,
    context: android.content.Context,
): Pair<List<Triple<Double, Double, Double>>, Double> {
    val center = map.cameraPosition.target ?: return emptyList<Triple<Double, Double, Double>>() to 0.0
    val zoom = map.cameraPosition.zoom
    val dm = context.resources.displayMetrics
    val kmPerPx = 360.0 / (512.0 * Math.pow(2.0, zoom)) * 111.32 *
        Math.cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2)
    val wKm = dm.widthPixels * kmPerPx
    val hKm = dm.heightPixels * kmPerPx
    val span = Math.sqrt(wKm * wKm + hKm * hKm) / 2.0
    val radius = 30.0
    val spacing = 42.0
    // full grid when small; center-clamped 12-cell grid at regional zooms
    val cols = Math.min(Math.ceil(wKm / spacing).toInt().coerceAtLeast(1), 4)
    val rows = Math.min(Math.ceil(hKm / spacing).toInt().coerceAtLeast(1), 3)
    val latPerKm = 1.0 / 111.32
    val lonPerKm = 1.0 / (111.32 * Math.cos(Math.toRadians(center.latitude)))
    val pts = ArrayList<Triple<Double, Double, Double>>(cols * rows)
    for (r in 0 until rows) {
        for (c in 0 until cols) {
            val lat = center.latitude + (r - (rows - 1) / 2.0) * spacing * latPerKm
            val lon = center.longitude + (c - (cols - 1) / 2.0) * spacing * lonPerKm
            pts.add(Triple(lat, lon, radius))
        }
    }
    return pts to span
}
