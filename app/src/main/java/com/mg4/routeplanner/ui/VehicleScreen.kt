package com.mg4.routeplanner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.VehicleProfile
import com.mg4.routeplanner.data.VehicleRegistry

@Composable
fun VehicleScreen(vm: PlanViewModel) {
    val state by vm.state.collectAsState()
    val selected = state.vehicle

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.DirectionsCar,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(26.dp),
                )
            }
            Column {
                Text("Vehicle", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Pick your car — the planner adapts battery, consumption and charge curve.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Text("Select vehicle", style = MaterialTheme.typography.titleSmall)
        VehicleRegistry.profiles.forEach { p ->
            VehicleCard(
                profile = p,
                selected = selected.id == p.id,
                onClick = { vm.setVehicle(p.id) },
            )
        }

        SpecsCard(selected)

        ChargeCurveCard(selected)

        TypicalConsumptionCard(selected)
    }
}

/** selectable vehicle card with a checkmark on the active one */
@Composable
private fun VehicleCard(profile: VehicleProfile, selected: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.DirectionsCar,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    profile.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    "%.0f kWh usable · %.0f km WLTP · %.0f kW DC".format(
                        profile.batteryUsableKwh, profile.wltpRangeKm, profile.maxDcPowerKw,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

/** quick specs of the selected vehicle */
@Composable
private fun SpecsCard(vehicle: VehicleProfile) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Specs", style = MaterialTheme.typography.titleSmall)
            SpecRow(
                icon = Icons.Filled.BatteryChargingFull,
                label = "Battery",
                value = "%.0f / %.0f kWh (usable / gross)".format(vehicle.batteryUsableKwh, vehicle.batteryGrossKwh),
            )
            SpecRow(
                icon = Icons.Filled.Straighten,
                label = "Range",
                value = "%.0f km WLTP".format(vehicle.wltpRangeKm),
            )
            SpecRow(
                icon = Icons.Filled.Bolt,
                label = "Consumption",
                value = "%.1f kWh/100 km WLTP".format(vehicle.wltpConsumptionKwhPer100km),
            )
            SpecRow(
                icon = Icons.Filled.Speed,
                label = "Fast charge",
                value = "%.0f kW DC · %.0f kW AC".format(vehicle.maxDcPowerKw, vehicle.acPowerKw),
            )
            SpecRow(
                icon = Icons.Filled.DirectionsCar,
                label = "Mass",
                value = "%.0f kg".format(vehicle.massKg),
            )
        }
    }
}

@Composable
private fun SpecRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** DC fast-charge curve: delivered power vs state of charge */
@Composable
private fun ChargeCurveCard(vehicle: VehicleProfile) {
    val curve = vehicle.chargeCurve
    val maxKw = curve.maxOf { it.second }
    val lineColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Fast-charge curve", style = MaterialTheme.typography.titleSmall)
            Text(
                "Delivered DC power vs battery state of charge",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .padding(top = 8.dp),
            ) {
                val padL = 38f
                val padR = 10f
                val padT = 14f
                val padB = 24f
                val pw = size.width - padL - padR
                val ph = size.height - padT - padB
                fun x(soc: Double): Float = padL + (soc.coerceIn(0.0, 1.0) * pw).toFloat()
                fun y(kw: Double): Float = padT + (ph - (kw / maxKw * ph)).toFloat()

                // mid gridline + baseline
                drawLine(gridColor, Offset(padL, y(maxKw / 2)), Offset(padL + pw, y(maxKw / 2)), 1f)
                drawLine(axisColor, Offset(padL, y(0.0)), Offset(padL + pw, y(0.0)), 2f)

                val fillPath = Path().apply {
                    moveTo(x(curve.first().first), y(0.0))
                    curve.forEach { (soc, kw) -> lineTo(x(soc), y(kw)) }
                    lineTo(x(curve.last().first), y(0.0))
                    close()
                }
                val linePath = Path().apply {
                    curve.forEachIndexed { i, (soc, kw) ->
                        if (i == 0) moveTo(x(soc), y(kw)) else lineTo(x(soc), y(kw))
                    }
                }

                drawPath(fillPath, lineColor.copy(alpha = 0.18f))
                drawPath(
                    linePath,
                    lineColor,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )

                // axis labels via native canvas
                val textPaint = android.graphics.Paint().apply {
                    color = axisColor.toArgb()
                    textSize = 11.sp.toPx()
                    textAlign = android.graphics.Paint.Align.RIGHT
                }
                drawContext.canvas.nativeCanvas.drawText("${maxKw.toInt()}", padL - 6f, padT + 4f, textPaint)
                drawContext.canvas.nativeCanvas.drawText("${(maxKw / 2).toInt()}", padL - 6f, y(maxKw / 2) + 4f, textPaint)
                textPaint.textAlign = android.graphics.Paint.Align.CENTER
                drawContext.canvas.nativeCanvas.drawText("0%", padL, size.height - 6f, textPaint)
                drawContext.canvas.nativeCanvas.drawText("50%", padL + pw * 0.5f, size.height - 6f, textPaint)
                drawContext.canvas.nativeCanvas.drawText("100%", padL + pw, size.height - 6f, textPaint)
            }
        }
    }
}

/**
 * "My typical consumption" (kWh/100 km) for the selected vehicle: scales the
 * physics model so its flat-90 prediction matches the user's real-world number.
 */
@Composable
private fun TypicalConsumptionCard(vehicle: VehicleProfile) {
    val context = LocalContext.current
    val cal = remember { CalibrationStore(context) }
    val model = remember(vehicle) { ConsumptionModel(vehicle, cal) }
    val reference = remember(model) { model.referenceKwhPer100km() }
    var typical by remember(vehicle.id) { mutableStateOf(cal.typicalConsumptionKwhPer100km(vehicle.id)) }
    val sliderValue = (typical ?: com.mg4.routeplanner.data.CalibrationStore.DEFAULT_TYPICAL_KWH_PER_100KM).toFloat()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text("My typical consumption", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                "Sets the model's baseline: your real-world kWh/100 km at reference speed " +
                    "(90 km/h flat). Elevation, wind and temperature still apply on top. " +
                    "OBD-learned bias refines on top.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "%.1f kWh/100 km (model predicts %.1f)".format(
                    typical ?: com.mg4.routeplanner.data.CalibrationStore.DEFAULT_TYPICAL_KWH_PER_100KM,
                    reference,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Slider(
                value = sliderValue.coerceIn(10f, 25f),
                onValueChange = {
                    typical = it.toDouble()
                    cal.setTypicalConsumption(vehicle.id, it.toDouble())
                },
                valueRange = 10f..25f,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = {
                    typical = null
                    cal.setTypicalConsumption(vehicle.id, null)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "Reset to default (%.1f)".format(com.mg4.routeplanner.data.CalibrationStore.DEFAULT_TYPICAL_KWH_PER_100KM)
                )
            }
        }
    }
}
