package com.mg4.routeplanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mg4.routeplanner.data.EnvStore
import com.mg4.routeplanner.data.EnvStore.EnvVar

@Composable
fun ConfigScreen() {
    val vars = remember { EnvStore.definitions }
    var values by remember {
        mutableStateOf(vars.associate { it.key to EnvStore.get(it.key) })
    }
    var savedMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Configuration", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Environment variables are read live at plan time — no restart needed. " +
                "Values are stored locally on this device.",
            style = MaterialTheme.typography.bodySmall,
        )

        vars.forEach { v ->
            EnvField(v, values[v.key] ?: v.default) { newValue ->
                values = values + (v.key to newValue)
                savedMessage = null
            }
        }

        Button(
            onClick = {
                vars.forEach { v ->
                    EnvStore.set(v.key, values[v.key] ?: v.default)
                }
                savedMessage = "Saved"
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save")
        }

        OutlinedButton(
            onClick = {
                vars.forEach { v ->
                    EnvStore.reset(v.key)
                    values = values + (v.key to v.default)
                }
                savedMessage = "Reset to defaults"
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Reset to defaults")
        }

        savedMessage?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        TypicalConsumptionSection()
    }
}

/**
 * "My typical consumption" (kWh/100 km): scales the physics model so its
 * flat-90 prediction matches the user's real-world number. OBD-learned bias
 * refines on top. Stored per vehicle.
 */
@Composable
private fun TypicalConsumptionSection() {
    val context = LocalContext.current
    val cal = remember { com.mg4.routeplanner.data.CalibrationStore(context) }
    val vehicle = com.mg4.routeplanner.data.VehicleRegistry.byId(com.mg4.routeplanner.RouteState.vehicleId)
    val model = remember { com.mg4.routeplanner.data.ConsumptionModel(vehicle, cal) }
    val reference = remember { model.referenceKwhPer100km() }
    var typical by remember { mutableStateOf(cal.typicalConsumptionKwhPer100km(vehicle.id)) }
    val sliderValue = (typical ?: reference).toFloat()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("My typical consumption", style = MaterialTheme.typography.titleSmall)
        Text(
            "Sets the model's baseline: your real-world kWh/100 km at reference speed " +
                "(90 km/h flat). Elevation, wind and temperature still apply on top. " +
                "Leave on auto to use the physics model; OBD-learned bias refines either way.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            if (typical != null) "%.1f kWh/100 km (model predicts %.1f)".format(typical!!, reference)
            else "Auto — model predicts %.1f kWh/100 km".format(reference),
            style = MaterialTheme.typography.bodyMedium,
        )
        androidx.compose.material3.Slider(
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
            Text("Use model default (auto)")
        }
    }
}

@Composable
private fun EnvField(v: EnvVar, value: String, onChange: (String) -> Unit) {
    var fieldValue by remember { mutableStateOf(value) }
    var visible by remember { mutableStateOf(!v.secret) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = fieldValue,
            onValueChange = {
                fieldValue = it
                onChange(it)
            },
            label = { Text(v.label) },
            supportingText = { Text(v.hint) },
            singleLine = true,
            visualTransformation = if (visible) {
                androidx.compose.ui.text.input.VisualTransformation.None
            } else {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            },
            trailingIcon = {
                if (v.secret) {
                    androidx.compose.material3.TextButton(onClick = { visible = !visible }) {
                        Text(if (visible) "Hide" else "Show")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
