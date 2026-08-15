package com.mg4.routeplanner.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.car.app.SurfaceContainer
import com.mg4.routeplanner.route.PlanResult
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the route polyline and charging-stop markers on a projected surface.
 * Reserved for the surface-based map rendering (not wired in scaffold).
 */
class RouteOverlay {

    private var container: SurfaceContainer? = null
    private var centerLat = 0.0
    private var centerLon = 0.0
    private var scalePxPerDeg = 0.0
    private var panX = 0f
    private var panY = 0f
    private var zoom = 1.0f

    private val routePaint = Paint().apply {
        color = Color.rgb(66, 133, 244)
        strokeWidth = 14f
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val stopPaint = Paint().apply {
        color = Color.rgb(52, 168, 83)
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    fun onSurfaceAvailable(surface: SurfaceContainer) {
        container = surface
        panX = 0f
        panY = 0f
        zoom = 1.0f
    }

    fun onSurfaceDestroyed() {
        container = null
    }

    val surface: SurfaceContainer? get() = container

    fun pan(dx: Float, dy: Float) {
        panX += dx
        panY += dy
    }

    fun scale(factor: Float) {
        zoom = (zoom * factor).coerceIn(0.2f, 5.0f)
    }

    fun draw(canvas: Canvas, plan: PlanResult) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0 || h <= 0 || plan.points.size < 2) return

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
        centerLat = (minLat + maxLat) / 2
        centerLon = (minLon + maxLon) / 2
        val dLat = max(0.001, (maxLat - minLat))
        val dLon = max(0.001, (maxLon - minLon))
        val aspect = (dLon * 1.5).coerceAtLeast(dLat)
        scalePxPerDeg = min(w, h) / aspect

        fun x(lon: Double): Float = ((lon - centerLon) * scalePxPerDeg + w / 2 + panX * zoom).toFloat()
        fun y(lat: Double): Float = (-(lat - centerLat) * scalePxPerDeg + h / 2 + panY * zoom).toFloat()

        canvas.drawColor(Color.rgb(18, 18, 24))

        val path = Path()
        plan.points.forEachIndexed { i, p ->
            val px = x(p.longitude)
            val py = y(p.latitude)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        canvas.drawPath(path, routePaint)

        for (stop in plan.stops) {
            val sx = x(stop.longitude)
            val sy = y(stop.latitude)
            canvas.drawCircle(sx, sy, 22f, stopPaint)
            canvas.drawCircle(sx, sy, 10f, dotPaint)
        }

        val start = plan.points.first()
        val end = plan.points.last()
        val markerPaint = Paint().apply { color = Color.WHITE }
        canvas.drawCircle(x(start.longitude), y(start.latitude), 12f, markerPaint)
        val endPaint = Paint().apply { color = Color.rgb(234, 67, 53) }
        canvas.drawCircle(x(end.longitude), y(end.latitude), 14f, endPaint)
    }
}
