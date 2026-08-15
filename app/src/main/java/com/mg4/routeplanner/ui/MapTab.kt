package com.mg4.routeplanner.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import com.mg4.routeplanner.route.PlanResult

private const val OSM_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private const val SRC_START = "pt-start"
private const val SRC_DEST = "pt-dest"
private const val SRC_STOPS = "pt-stops"
private const val SRC_ROUTE = "route"
private const val SRC_MY_LOC = "pt-my-loc"
private const val SRC_CHARGERS = "pt-chargers"

/**
 * OSM map tab: tap/long-press to place start/destination, drag markers,
 * plan button, route overlay, current-location dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapTab(vm: PlanViewModel) {
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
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
    var pickMode by remember { mutableStateOf(PickMode.DESTINATION) }
    var maplibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var plan by remember { mutableStateOf<PlanResult?>(RouteState.plan) }
    var myLoc by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var startMarker by remember { mutableStateOf<Marker?>(null) }
    var destMarker by remember { mutableStateOf<Marker?>(null) }
    var dragTarget by remember { mutableStateOf<String?>(null) }
    var showChargers by remember { mutableStateOf(true) }
    var selectedCharger by remember { mutableStateOf<ChargerInfo?>(null) }
    var lastChargerCenter by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val chargerScope = rememberCoroutineScope()

    // search
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<com.mg4.routeplanner.data.net.Geocoder.Place>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var applyAfterPermission by remember { mutableStateOf(false) }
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

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            locateMe()
            if (applyAfterPermission) {
                applyMyLocationToPick()
                applyAfterPermission = false
            }
        }
    }

    fun refreshChargers(map: MapLibreMap) {
        if (!showChargers) return
        val center = map.cameraPosition.target ?: return
        val zoom = map.cameraPosition.zoom
        val last = lastChargerCenter
        if (last != null &&
            com.mg4.routeplanner.data.GeoTools.distanceKm(last.first, last.second, center.latitude, center.longitude) < 3.0
        ) return
        lastChargerCenter = center.latitude to center.longitude
        chargerScope.launch {
            val radius = when {
                zoom < 7 -> 60.0
                zoom < 9 -> 30.0
                zoom < 11 -> 15.0
                else -> 8.0
            }
            val chargers = try {
                vm.fetchChargers(center.latitude, center.longitude, radius)
            } catch (e: Exception) {
                android.util.Log.w("Chargers", "fetch failed: ${e.message}")
                emptyList()
            }
            android.util.Log.d("Chargers", "fetched ${chargers.size} chargers radius=$radius")
            placeChargers(map, chargers)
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
        when (pickMode) {
            PickMode.START -> vm.setStart(lat, lon, place.displayName)
            PickMode.DESTINATION -> vm.setEnd(lat, lon, place.displayName)
        }
        query = ""
        suggestions = emptyList()
        maplibreMap?.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(place.latitude, place.longitude))
                    .zoom(12.0)
                    .build()
            )
        )
    }

    LaunchedEffect(state.plan) { plan = state.plan }

    // while navigating the OBD service rewrites RouteState.plan live; keep the map in sync
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            plan = RouteState.plan
        }
    }

    // sync markers with vm state (external edits from Planner tab / locate).
    // markers are created lazily so no phantom marker shows at (0,0)
    LaunchedEffect(state.startLat, state.startLon, maplibreMap) {
        val map = maplibreMap ?: return@LaunchedEffect
        val lat = state.startLat.toDoubleOrNull()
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

    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context)
    }

    DisposableEffect(Unit) {
        mapView.onCreate(null)
        mapView.onStart()
        mapView.getMapAsync { map ->
            map.setStyle(Style.Builder().fromUri(OSM_STYLE_URL)) {
                maplibreMap = map
                installLayers(map)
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
                val hit = chargerAt(map, latLng)
                if (hit != null) {
                    selectedCharger = hit
                } else {
                    selectedCharger = null
                    if (markerNear(map, latLng, startMarker, destMarker) == null) {
                        pickPoint(vm, latLng, pickMode)
                    }
                }
                true
            }

            // drag: marker follows camera center; commit on camera idle
            map.addOnCameraMoveListener {
                val t = dragTarget ?: return@addOnCameraMoveListener
                val center = map.cameraPosition.target ?: return@addOnCameraMoveListener
                when (t) {
                    SRC_START -> startMarker?.setPosition(center)
                    SRC_DEST -> destMarker?.setPosition(center)
                }
            }
            map.addOnCameraIdleListener {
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

        // search bar + suggestions (top)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(if (pickMode == PickMode.START) "Search start location…" else "Search destination…") },
                singleLine = true,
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
                Text(
                    "Searching…",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.background(MaterialTheme.colorScheme.surface),
                )
            }
            if (searchFocused) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column {
                        Text(
                            "My current location",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { myLocationOrAskPermission(thenApply = true) }
                                .padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        suggestions.forEach { place ->
                            Text(
                                place.displayName,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { applyPlace(place) }
                                    .padding(12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { myLocationOrAskPermission(thenApply = false) },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .padding(top = 72.dp),
        ) {
            Icon(Icons.Filled.LocationOn, contentDescription = "My location")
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
                Button(
                    onClick = vm::plan,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f).height(36.dp),
                ) {
                    Text(if (state.busy) "Planning…" else "Plan route", maxLines = 1)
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
                    modifier = Modifier.weight(1f).height(32.dp),
                )
                OutlinedButton(
                    onClick = { vm.swapStartEnd() },
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) { Text("Swap", maxLines = 1) }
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
                    modifier = Modifier.weight(1f).height(32.dp),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // vehicle selector
                var vehicleExpanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(
                        onClick = { vehicleExpanded = true },
                        modifier = Modifier.height(32.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Text(state.vehicle.trim, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                    }
                    DropdownMenu(expanded = vehicleExpanded, onDismissRequest = { vehicleExpanded = false }) {
                        com.mg4.routeplanner.data.VehicleRegistry.profiles.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.displayName, style = MaterialTheme.typography.bodySmall) },
                                onClick = {
                                    vehicleExpanded = false
                                    vm.setVehicle(p.id)
                                }
                            )
                        }
                    }
                }
                FilterChip(
                    selected = showChargers,
                    onClick = {
                        showChargers = !showChargers
                        selectedCharger = null
                        if (showChargers) {
                            // force a fresh fetch regardless of camera movement
                            lastChargerCenter = null
                            maplibreMap?.let { refreshChargers(it) }
                        } else {
                            lastChargerCenter = null
                            placeChargers(maplibreMap ?: return@FilterChip, emptyList())
                        }
                    },
                    label = { Text("Chargers", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.height(32.dp),
                )
                // start SoC
                Text(
                    "SoC ${(state.startSoc * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(0.4f),
                )
                Slider(
                    value = state.startSoc,
                    onValueChange = vm::setStartSoc,
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.05f..1f,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Max ${(state.maxChargeSoc * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = state.maxChargeSoc,
                    onValueChange = { vm.setMaxChargeSoc(it) },
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.5f..0.95f,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Arrival ${(state.arrivalBufferSoc * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = state.arrivalBufferSoc,
                    onValueChange = { vm.setArrivalBufferSoc(it) },
                    onValueChangeFinished = { vm.clearRoute() },
                    valueRange = 0.05f..0.30f,
                    modifier = Modifier.weight(1f),
                )
            }
            if (state.plan != null) {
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
            state.plan?.let { plan ->
                Text(
                    "%.0f km · %.0f min total · arrival %.0f%% SoC · ETA %s".format(
                        plan.distanceKm,
                        plan.durationMinutes,
                        plan.arrivalSoc * 100,
                        java.time.LocalTime.now()
                            .plusMinutes(plan.durationMinutes.toLong())
                            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                )
                var priorChargeMin = 0.0
                plan.stops.take(3).forEach { stop ->
                    // arrivalMinutes is drive time only: add charging time at earlier stops
                    val eta = java.time.LocalTime.now()
                        .plusMinutes(stop.arrivalMinutes.toLong() + priorChargeMin.toLong())
                        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                    Text(
                        "⛽ ${stop.name} — at ${stop.distanceFromStartKm.toInt()} km, " +
                            "arrive ${(stop.arrivalSoc * 100).toInt()}%, charge ${stop.chargeMinutes.toInt()} min, " +
                            "ETA $eta",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                    )
                    priorChargeMin += stop.chargeMinutes
                }
                if (plan.stops.size > 3) {
                    Text("… +${plan.stops.size - 3} more stops", style = MaterialTheme.typography.bodySmall)
                }
            }
            selectedCharger?.let { info ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                info.name,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                            )
                            TextButton(onClick = { selectedCharger = null }) { Text("×") }
                        }
                        Text(
                            "${info.powerKw.toInt()} kW · ${info.connector}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = {
                            vm.setEnd(
                                "%.6f".format(info.latitude),
                                "%.6f".format(info.longitude),
                                info.name,
                            )
                            selectedCharger = null
                            pickMode = PickMode.START
                        }) {
                            Text("Set as destination", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
                state.error?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 2)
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

enum class PickMode { START, DESTINATION }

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
private class MarkerIcons(context: android.content.Context) {
    val start: org.maplibre.android.annotations.Icon
    val dest: org.maplibre.android.annotations.Icon

    init {
        fun make(fillColor: Int): org.maplibre.android.annotations.Icon {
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
            return IconFactory.getInstance(context).fromBitmap(bmp)
        }
        start = make(Color.rgb(33, 150, 243))     // blue
        dest = make(Color.rgb(234, 67, 53))       // red
    }
}

@Composable
private fun MapOverlayUpdater(map: MapLibreMap, plan: PlanResult?, myLoc: Pair<Double, Double>?) {
    LaunchedEffect(plan) {
        drawRoute(map, plan)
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
    // chargers: small circles when zoomed out, big pins when zoomed in
    style.addSource(GeoJsonSource(SRC_CHARGERS, FeatureCollection.fromFeatures(listOf())))
    style.addImage("charger-pin", chargerPinBitmap())
    style.addLayer(
        CircleLayer("pt-chargers-circles", SRC_CHARGERS)
            .withFilter(Expression.lt(Expression.zoom(), Expression.literal(11)))
            .withProperties(
                PropertyFactory.circleColor(Color.rgb(0, 150, 136)),
                PropertyFactory.circleRadius(4.5f),
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(1.5f),
            )
    )
    style.addLayer(
        SymbolLayer("pt-chargers-pins", SRC_CHARGERS)
            .withFilter(Expression.gte(Expression.zoom(), Expression.literal(11)))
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
}

private fun placeChargers(map: MapLibreMap, chargers: List<com.mg4.routeplanner.data.net.OcmClient.Charger>) {
    val source = map.style?.getSourceAs<GeoJsonSource>(SRC_CHARGERS) ?: return
    val features = chargers.map { c ->
        Feature.fromGeometry(Point.fromLngLat(c.longitude, c.latitude))
            .apply {
                addStringProperty("name", c.name)
                addNumberProperty("power", c.powerKw)
                addStringProperty("connector", c.connector)
            }
    }
    source.setGeoJson(FeatureCollection.fromFeatures(features))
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

private fun chargerAt(map: MapLibreMap, latLng: LatLng): ChargerInfo? {
    val screen = map.getProjection().toScreenLocation(latLng)
    val features = runCatching {
        map.queryRenderedFeatures(screen, "pt-chargers-circles", "pt-chargers-pins")
    }.getOrDefault(emptyList())
    val f = features.firstOrNull() ?: return null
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

private fun drawRoute(map: MapLibreMap, plan: PlanResult?) {
    val style = map.style ?: return
    val routeSource = style.getSourceAs<GeoJsonSource>(SRC_ROUTE) ?: return
    val stopsSource = style.getSourceAs<GeoJsonSource>(SRC_STOPS) ?: return

    if (plan == null || plan.points.size < 2) {
        routeSource.setGeoJson(FeatureCollection.fromFeatures(listOf()))
        stopsSource.setGeoJson(FeatureCollection.fromFeatures(listOf()))
        return
    }
    val coords = plan.points.map { Point.fromLngLat(it.longitude, it.latitude) }
    routeSource.setGeoJson(
        FeatureCollection.fromFeatures(
            listOf(Feature.fromGeometry(LineString.fromLngLats(coords)))
        )
    )
    stopsSource.setGeoJson(
        FeatureCollection.fromFeatures(
            plan.stops.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }
        )
    )

    // fit camera to route bounding box with zoom computed from the span
    var minLat = Double.MAX_VALUE
    var maxLat = -Double.MAX_VALUE
    var minLon = Double.MAX_VALUE
    var maxLon = -Double.MAX_VALUE
    for (p in plan.points) {
        if (p.latitude < minLat) minLat = p.latitude
        if (p.latitude > maxLat) maxLat = p.latitude
        if (p.longitude < minLon) minLon = p.longitude
        if (p.longitude > maxLon) maxLon = p.longitude
    }
    val latSpan = maxLat - minLat
    val lonSpan = maxLon - minLon
    val latZoom = spanToZoom(latSpan, mapHeightPx = 1900.0)
    val lonZoom = spanToZoom(lonSpan, mapHeightPx = 1900.0)
    val zoom = minOf(latZoom, lonZoom, 16.0).coerceAtLeast(3.0)
    val camera = CameraPosition.Builder()
        .target(LatLng((minLat + maxLat) / 2, (minLon + maxLon) / 2))
        .zoom(zoom)
        .build()
    map.animateCamera(CameraUpdateFactory.newCameraPosition(camera))
}

/** web-mercator zoom level that fits a span (degrees) vertically (world = 512 px at zoom 0) */
private fun spanToZoom(spanDeg: Double, mapHeightPx: Double): Double {
    val effective = (spanDeg + 0.0005).coerceAtLeast(0.001)
    return Math.log(360.0 * mapHeightPx / (512.0 * effective)) / Math.log(2.0)
}
