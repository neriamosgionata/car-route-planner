package com.mg4.routeplanner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Environment variables", style = MaterialTheme.typography.titleSmall)
                }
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
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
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
                    Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                    Text("Reset to defaults")
                }

                savedMessage?.let { msg ->
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        BulkCacheSection()
    }
}

/** "cache all European chargers" — batched quadtree downloader (see ChargerBulkCache) */
@Composable
private fun BulkCacheSection() {
    val status by com.mg4.routeplanner.data.ChargerBulkCache.status.collectAsState()
    var cachedCount by remember { mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(status.running, status.chargersAdded) {
        cachedCount = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.mg4.routeplanner.data.ChargerStore.chargerDao.count()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text("Charger cache", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                "Downloads ALL chargers in Europe in batches (quadtree: coarse grid, " +
                    "splitting where the 500-result cap binds). Progress survives app " +
                    "restarts and pauses at the daily API budget — resume anytime. " +
                    "Cached chargers are then shown offline on the map.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (status.running) {
                Text(
                    "${status.done} points · ${status.requestsThisRun} requests · ${status.chargersAdded} chargers cached",
                    style = MaterialTheme.typography.bodyMedium,
                )
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { com.mg4.routeplanner.data.ChargerBulkCache.cancel() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Cancel")
                }
            } else {
                Text(
                    if (status.message.isNotEmpty()) {
                        status.message
                    } else {
                        cachedCount?.let { "$it chargers cached locally." } ?: "Counting cached chargers…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = { com.mg4.routeplanner.data.ChargerBulkCache.start() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                    Text(if (status.chargersAdded > 0) "Resume caching" else "Cache all European chargers")
                }
            }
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
