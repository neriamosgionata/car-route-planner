package com.mg4.routeplanner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.obd.ObdState
import com.mg4.routeplanner.route.PlanResult
import kotlinx.coroutines.delay

@Composable
fun ObdScreen(vm: ObdViewModel) {
    val state by vm.state.collectAsState()
    val readings by ObdState.readings.collectAsState()
    val pidResults by ObdState.pidTestResults.collectAsState()

    // the plan is rewritten live by the OBD service while navigating
    var livePlan by remember { mutableStateOf<PlanResult?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            livePlan = RouteState.plan
            delay(2000)
        }
    }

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
                    Icons.Filled.Speed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(26.dp),
                )
            }
            Column {
                Text("OBD Telemetry", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (readings.connected) "Connected: ${readings.deviceName}" else "Not connected",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (readings.connected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }

        // connection issues
        if (!state.bluetoothEnabled) {
            Text("Bluetooth is off", color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::requestBluetoothEnable) { Text("Enable Bluetooth") }
        } else if (!state.hasBluetoothPermission) {
            Text("Bluetooth permission required", color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::openBluetoothSettings) { Text("Grant in settings") }
        }

        // live telemetry grid
        if (readings.connected) {
            BigStatCard(
                icon = Icons.Filled.BatteryChargingFull,
                label = "Battery SoC",
                value = readings.soc?.let { "%.1f".format(it) } ?: "—",
                unit = "%",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(
                    icon = Icons.Filled.Speed,
                    label = "Speed",
                    value = readings.speedKmh?.let { "%.0f".format(it) } ?: "—",
                    unit = "km/h",
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    icon = Icons.Filled.Bolt,
                    label = "HV voltage",
                    value = readings.hvVoltageV?.let { "%.1f".format(it) } ?: "—",
                    unit = "V",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard(
                    icon = Icons.Filled.ElectricBolt,
                    label = "HV current",
                    value = readings.hvCurrentA?.let { "%.1f".format(it) } ?: "—",
                    unit = "A",
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    icon = Icons.Filled.Thermostat,
                    label = "Battery temp",
                    value = readings.batteryTempC?.let { "%.0f".format(it) } ?: "—",
                    unit = "°C",
                    modifier = Modifier.weight(1f),
                )
            }
            StatCard(
                icon = Icons.Filled.BatteryFull,
                label = "12V voltage",
                value = readings.voltage12v?.let { "%.2f".format(it) } ?: "—",
                unit = "V",
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // live route projection while navigating
        if (RouteState.navigating && livePlan != null) {
            val p = livePlan!!
            val eta = java.time.LocalTime.now()
                .plusMinutes(p.durationMinutes.toLong())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            val factor = ObdState.lastLiveFactor
            val remainingKm = (p.distanceKm - ObdState.tripKmDriven).coerceAtLeast(0.0)
            val progress = if (p.distanceKm > 0) {
                (ObdState.tripKmDriven / p.distanceKm).toFloat().coerceIn(0f, 1f)
            } else 0f
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Filled.Route,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "Live route projection",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Text(
                        buildString {
                            append("Arrival: %.0f%% SoC · ETA %s\n".format(p.arrivalSoc * 100, eta))
                            append("Remaining: %.0f min (%.0f km at %.0f km/h)".format(
                                p.durationMinutes, remainingKm, p.avgSpeedKmh,
                            ))
                            factor?.let { append("\nLive consumption factor: %.2f×".format(it)) }
                            append("\nDriven: %.0f km".format(ObdState.tripKmDriven))
                            if (ObdState.tripHvEnergyKwh != 0.0) {
                                append("\nHV energy (∫V·I): %.2f kWh".format(ObdState.tripHvEnergyKwh))
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    p.stops.take(2).forEach { stop ->
                        Text(
                            "→ ${stop.name} — at ${stop.distanceFromStartKm.toInt()} km, " +
                                "arrive ${(stop.arrivalSoc * 100).toInt()}%, charge ${stop.chargeMinutes.toInt()} min",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }

        // paired devices
        if (state.bluetoothEnabled && state.hasBluetoothPermission) {
            Text("Paired devices", style = MaterialTheme.typography.titleSmall)
            if (state.devices.isEmpty()) {
                Text("No paired devices. Pair your ELM327 dongle in Bluetooth settings first.")
                OutlinedButton(onClick = vm::openBluetoothSettings) { Text("Bluetooth settings") }
            }
            state.devices.forEach { device ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Bluetooth,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(vm.deviceLabel(device), modifier = Modifier.weight(1f))
                        if (readings.connected) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                )
                                Text(
                                    "Connected",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        } else {
                            Button(
                                onClick = { vm.connect(device) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp),
                            ) {
                                Text("Connect")
                            }
                        }
                    }
                }
            }
            if (readings.connected) {
                OutlinedButton(
                    onClick = vm::disconnect,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Power, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                    Text("Disconnect")
                }
            }
        }

        if (readings.connected) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Filled.Build,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text("PID test", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Tests every known PID once and reports which ones your car answers. " +
                            "This identifies which SoC PID (MG4 candidates) works on your vehicle.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = vm::requestPidTest, modifier = Modifier.fillMaxWidth()) {
                        Text("Run PID test")
                    }
                    pidResults?.forEach { (label, value) ->
                        Text("$label: $value", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Calibration", style = MaterialTheme.typography.titleMedium)
                }
                Text("Current bias: %.3f (1.0 = model neutral)".format(state.bias))
                Text(
                    "How it works: with OBD connected, start navigation — trip start SoC is captured. " +
                        "Drive the planned route, then tap Calibrate. The app compares predicted vs actual " +
                        "energy and adjusts the model.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = vm::calibrateFromTrip, modifier = Modifier.fillMaxWidth()) {
                    Text("Calibrate from last trip")
                }
                OutlinedButton(onClick = vm::resetBias, modifier = Modifier.fillMaxWidth()) {
                    Text("Reset bias")
                }
                state.calibrateMessage?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text(
            "Notes: standard PIDs work on any ELM327. SoC on the MG4 is read via UDS 0x22 " +
                "candidates (0A01/0B01/0A04) or fuel level — verify which one works on your car; " +
                "the app tries them in order. PID list: obd/ObdPid.kt",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** big full-width metric card (battery SoC) */
@Composable
private fun BigStatCard(icon: ImageVector, label: String, value: String, unit: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Column {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    "$value $unit",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

/** compact metric card for the telemetry grid */
@Composable
private fun StatCard(
    icon: ImageVector,
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(
                        MaterialTheme.colorScheme.primaryContainer,
                        RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "$value $unit",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                )
            }
        }
    }
}
