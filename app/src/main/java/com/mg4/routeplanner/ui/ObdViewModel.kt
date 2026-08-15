package com.mg4.routeplanner.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.obd.ObdService
import com.mg4.routeplanner.obd.ObdState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ObdViewModel(application: android.app.Application) : AndroidViewModel(application) {

    data class UiState(
        val devices: List<BluetoothDevice> = emptyList(),
        val hasBluetoothPermission: Boolean = false,
        val bluetoothEnabled: Boolean = false,
        val bias: Double = 1.0,
        val calibrateMessage: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val calibration = CalibrationStore(getApplication<android.app.Application>())

    @android.annotation.SuppressLint("MissingPermission")
    fun deviceLabel(device: BluetoothDevice): String =
        runCatching { device.name }.getOrNull() ?: device.address

    fun refresh() {
        val hasPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(getApplication<android.app.Application>(), Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(getApplication<android.app.Application>(), Manifest.permission.BLUETOOTH) ==
                PackageManager.PERMISSION_GRANTED
        }
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val enabled = adapter?.isEnabled == true
        val devices = if (hasPerm && enabled) {
            adapter.bondedDevices?.toList() ?: emptyList()
        } else {
            emptyList()
        }
        _state.update {
            it.copy(
                devices = devices,
                hasBluetoothPermission = hasPerm,
                bluetoothEnabled = enabled,
                bias = calibration.bias(RouteState.vehicleId),
            )
        }
    }

    fun connect(device: BluetoothDevice) {
        if (!state.value.hasBluetoothPermission) {
            openBluetoothSettings()
            return
        }
        val intent = Intent(getApplication<android.app.Application>(), ObdService::class.java)
            .setAction(ObdService.ACTION_CONNECT)
            .putExtra(ObdService.EXTRA_ADDRESS, device.address)
        ContextCompat.startForegroundService(getApplication<android.app.Application>(), intent)
    }

    fun disconnect() {
        val intent = Intent(getApplication<android.app.Application>(), ObdService::class.java)
            .setAction(ObdService.ACTION_DISCONNECT)
        getApplication<android.app.Application>().startService(intent)
    }

    fun requestPidTest() {
        ObdState.pidTestRequested = true
    }

    fun requestBluetoothEnable() {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        getApplication<android.app.Application>().startActivity(intent)
    }

    fun openBluetoothSettings() {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        getApplication<android.app.Application>().startActivity(intent)
    }

    /**
     * Calibrates the consumption bias from the last completed trip:
     * compares the predicted energy of the planned route with the actual
     * battery drain measured via OBD.
     */
    fun calibrateFromTrip() {
        viewModelScope.launch {
            val plan = RouteState.plan
            val drop = ObdState.tripSocDropFraction()
            val vehicle = VehicleRegistry.byId(RouteState.vehicleId)
            when {
                plan == null -> _state.update {
                    it.copy(calibrateMessage = "No planned route to compare against. Plan a route first.")
                }
                drop == null -> _state.update {
                    it.copy(calibrateMessage = "No OBD trip data. Start navigation with OBD connected, drive the planned route, then calibrate.")
                }
                ObdState.tripSawCharge -> _state.update {
                    it.copy(calibrateMessage = "Trip included a charging stop — calibration compares whole-route prediction vs battery drop, so it needs one continuous drive without recharging.")
                }
                else -> {
                    val predictedKwh = plan.totalEnergyKwh
                    val actualKwh = drop * vehicle.batteryUsableKwh
                    calibration.observe(vehicle.id, predictedKwh, actualKwh)
                    ObdState.resetTripSoc()
                    _state.update {
                        it.copy(
                            bias = calibration.bias(vehicle.id),
                            calibrateMessage = "Calibrated: predicted %.1f kWh, actual %.1f kWh → bias %.3f".format(
                                predictedKwh, actualKwh, calibration.bias(vehicle.id)
                            ),
                        )
                    }
                }
            }
        }
    }

    fun resetBias() {
        calibration.reset(RouteState.vehicleId)
        _state.update {
            it.copy(bias = calibration.bias(RouteState.vehicleId), calibrateMessage = "Bias reset to 1.0")
        }
    }
}
