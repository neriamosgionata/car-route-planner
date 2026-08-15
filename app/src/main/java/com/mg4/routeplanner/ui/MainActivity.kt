package com.mg4.routeplanner.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.mg4.routeplanner.data.EnvStore.init(applicationContext)
        setContent {
            MaterialTheme {
                val vm: PlanViewModel = viewModel()
                val ovm: ObdViewModel = viewModel()
                val state by vm.state.collectAsState()
                var tab by remember { mutableStateOf(0) }

                LaunchedEffect(tab) {
                    if (tab == 1) ovm.refresh()
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { tab = 0 },
                            modifier = Modifier.weight(1f),
                        ) { Text("Map") }
                        OutlinedButton(
                            onClick = { tab = 1 },
                            modifier = Modifier.weight(1f),
                        ) { Text("OBD") }
                        OutlinedButton(
                            onClick = { tab = 2 },
                            modifier = Modifier.weight(1f),
                        ) { Text("Config") }
                    }
                    when (tab) {
                        0 -> MapTab(vm)
                        1 -> ObdScreen(ovm)
                        2 -> ConfigScreen()
                    }
                }
            }
        }
    }
}
