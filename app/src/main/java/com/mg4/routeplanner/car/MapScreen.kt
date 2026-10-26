package com.mg4.routeplanner.car

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarText
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapTemplate
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.route.PlanResult

/**
 * Main Android Auto screen: map with the planned route summary and actions.
 *
 * The route is drawn onto the projected car surface via AppManager's
 * SurfaceCallback (Car App Library 1.4+ API).
 */
class MapScreen(carContext: CarContext) : Screen(carContext) {

    private val overlay = RouteOverlay()
    private var lastPlan: PlanResult? = null
    private val appManager: AppManager = carContext.getCarService(AppManager::class.java)

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(container: SurfaceContainer) {
            overlay.onSurfaceAvailable(container)
            renderSurface()
        }

        override fun onSurfaceDestroyed(container: SurfaceContainer) {
            overlay.onSurfaceDestroyed()
        }

        override fun onScroll(dx: Float, dy: Float) {
            overlay.pan(dx, dy)
            renderSurface()
        }

        override fun onFling(vx: Float, vy: Float) {
            overlay.pan(vx / 4, vy / 4)
            renderSurface()
        }

        override fun onScale(scale: Float, oldScale: Float, focusX: Float) {
            overlay.scale(scale / oldScale)
            renderSurface()
        }
    }

    init {
        appManager.setSurfaceCallback(surfaceCallback)
        lifecycle.addObserver(object : androidx.lifecycle.LifecycleEventObserver {
            override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: androidx.lifecycle.Lifecycle.Event) {
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                    appManager.setSurfaceCallback(null)
                }
            }
        })
    }

    /** draws the route onto the projected car surface */
    private fun renderSurface() {
        val plan = lastPlan ?: return
        val container = overlay.surface ?: return
        val surface = container.getSurface() ?: return
        val canvas: Canvas = surface.lockHardwareCanvas() ?: return
        try {
            runCatching { overlay.draw(canvas, plan) }
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
    }

    override fun onGetTemplate(): Template {
        val plan = RouteState.plan
        lastPlan = plan
        renderSurface()

        if (plan == null) {
            return androidx.car.app.model.MessageTemplate.Builder(
                CarText.create("No route planned yet.\nPlan a route in the phone app, then come back here.")
            )
                .setHeaderAction(Action.APP_ICON)
                .build()
        }

        val header = Header.Builder()
            .setTitle(if (RouteState.navigating) "Navigating" else "Route planned")
            .setStartHeaderAction(Action.APP_ICON)
            .addEndHeaderAction(
                Action.Builder()
                    .setTitle("Stops")
                    .setOnClickListener { screenManager.push(StopListScreen(carContext, plan)) }
                    .build()
            )
            .build()

        // route summary as a pane list
        val rowBuilder = ItemList.Builder()
        rowBuilder.addItem(
            Row.Builder()
                .setTitle(CarText.create(formatSummary(plan)))
                .build()
        )
        rowBuilder.addItem(
            Row.Builder()
                .setTitle(CarText.create("Arrival ${"%.0f".format(plan.arrivalSoc * 100)}% SoC"))
                .addText(CarText.create("Energy ${"%.1f".format(plan.totalEnergyKwh)} kWh"))
                .build()
        )
        if (plan.hasChargingStops) {
            rowBuilder.addItem(
                Row.Builder()
                    .setTitle(CarText.create("${plan.stops.size} charging stop(s)"))
                    .addText(CarText.create(plan.stops.joinToString("\n") { stop ->
                        "${stop.name} · ${stop.chargeMinutes.toInt()} min @ ${stop.powerKw.toInt()} kW"
                    }))
                    .build()
            )
        }
        val mapController = MapController.Builder()
            .setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle("Start")
                            .setOnClickListener {
                                RouteState.navigating = true
                                screenManager.push(NavScreen(carContext))
                            }
                            .build()
                    )
                    .addAction(
                        Action.Builder()
                            .setTitle("Stops")
                            .setOnClickListener { screenManager.push(StopListScreen(carContext, plan)) }
                            .build()
                    )
                    .build()
            )
            .build()

        return MapTemplate.Builder()
            .setHeader(header)
            .setItemList(rowBuilder.build())
            .setMapController(mapController)
            .build()
    }

    private fun formatSummary(plan: PlanResult): String {
        val stops = if (plan.stops.isEmpty()) "no charging stops" else "${plan.stops.size} charging stop(s)"
        // durationMinutes already includes all charging time
        val base = "${"%.1f".format(plan.distanceKm)} km · ${"%.0f".format(plan.durationMinutes)} min · $stops"
        val notice = com.mg4.routeplanner.data.RoadModeStore.notice(plan.requestedRoadMode, plan.usedRoadMode)
        return if (notice != null) "$base · $notice" else base
    }
}
