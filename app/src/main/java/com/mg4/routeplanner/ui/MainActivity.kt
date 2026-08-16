package com.mg4.routeplanner.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mg4.routeplanner.ui.theme.AppTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.mg4.routeplanner.data.EnvStore.init(applicationContext)
        com.mg4.routeplanner.data.ChargerStore.init(applicationContext)
        setContent {
            AppTheme {
                val vm: PlanViewModel = viewModel()
                val ovm: ObdViewModel = viewModel()
                var tab by remember { mutableIntStateOf(0) }

                LaunchedEffect(tab) {
                    if (tab == 1) ovm.refresh()
                }

                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavItem("Map", Icons.Filled.Map, 0, tab) { tab = 0 }
                            NavItem("Vehicle", Icons.Filled.DirectionsCar, 1, tab) { tab = 1 }
                            NavItem("OBD", Icons.Filled.Speed, 2, tab) { tab = 2 }
                            NavItem("Config", Icons.Filled.Settings, 3, tab) { tab = 3 }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (tab) {
                            0 -> MapTab(vm)
                            1 -> VehicleScreen(vm)
                            2 -> ObdScreen(ovm)
                            3 -> ConfigScreen()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.NavItem(
    label: String,
    icon: ImageVector,
    index: Int,
    selectedTab: Int,
    onClick: () -> Unit,
) {
    NavigationBarItem(
        selected = selectedTab == index,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = label) },
        label = { Text(label) },
    )
}
