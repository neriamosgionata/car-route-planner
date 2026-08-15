package com.mg4.routeplanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
        Text("OBD Telemetry", style = MaterialTheme.typography.headlineSmall)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (readings.connected) "Connected: ${readings.deviceName}" else "Not connected",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "SoC: ${readings.soc?.let { "%.1f%%".format(it) } ?: "—"}\n" +
                        "Speed: ${readings.speedKmh?.let { "%.0f km/h".format(it) } ?: "—"}\n" +
                        "HV voltage: ${readings.hvVoltageV?.let { "%.1f V".format(it) } ?: "—"}\n" +
                        "HV current: ${readings.hvCurrentA?.let { "%.1f A".format(it) } ?: "—"}\n" +
                        "Battery temp: ${readings.batteryTempC?.let { "%.0f °C".format(it) } ?: "—"}\n" +
                        "12V voltage: ${readings.voltage12v?.let { "%.2f V".format(it) } ?: "—"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (!state.bluetoothEnabled) {
            Text("Bluetooth is off", color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::requestBluetoothEnable) { Text("Enable Bluetooth") }
        } else if (!state.hasBluetoothPermission) {
            Text("Bluetooth permission required", color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::openBluetoothSettings) { Text("Grant in settings") }
        } else {
            Text("Paired devices:", style = MaterialTheme.typography.titleSmall)
            if (state.devices.isEmpty()) {
                Text("No paired devices. Pair your ELM327 dongle in Bluetooth settings first.")
                OutlinedButton(onClick = vm::openBluetoothSettings) { Text("Bluetooth settings") }
            }
            state.devices.forEach { device ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(vm.deviceLabel(device), modifier = Modifier.weight(1f))
        if (RouteState.navigating && livePlan != null) {
            val p = livePlan!!
            val eta = java.time.LocalTime.now()
                .plusMinutes(p.durationMinutes.toLong())
                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            val factor = ObdState.lastLiveFactor
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Live route projection", style = MaterialTheme.typography.titleMedium)
                    Text(
                        buildString {
                            append("Arrival: %.0f%% SoC · ETA %s\n".format(p.arrivalSoc * 100, eta))
                            append("Remaining: %.0f min (%.0f km at %.0f km/h)\n".format(
                                p.durationMinutes,
                                (p.distanceKm - ObdState.tripKmDriven).coerceAtLeast(0.0),
                                p.avgSpeedKmh,
                            ))
                            factor?.let { append("Live consumption factor: %.2f×\n".format(it)) }
                            append("Driven: %.0f km".format(ObdState.tripKmDriven))
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    p.stops.take(2).forEach { stop ->
                        Text(
                            "→ ${stop.name} — at ${stop.distanceFromStartKm.toInt()} km, " +
                                "arrive ${(stop.arrivalSoc * 100).toInt()}%, charge ${stop.chargeMinutes.toInt()} min",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        if (readings.connected) {
                        OutlinedButton(onClick = vm::disconnect) { Text("Disconnect") }
                    } else {
                        Button(onClick = { vm.connect(device) }) { Text("Connect") }
                    }
                }
            }
        }

        if (readings.connected) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("PID test", style = MaterialTheme.typography.titleMedium)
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
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Calibration", style = MaterialTheme.typography.titleMedium)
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
        )
    }
}
