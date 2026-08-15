package com.mg4.routeplanner.obd

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.util.UUID

/**
 * ELM327 serial protocol over Bluetooth RFCOMM.
 */
class Elm327 {

    private var socket: BluetoothSocket? = null
    private var input: DataInputStream? = null
    private var output: DataOutputStream? = null

    val isConnected: Boolean get() = socket?.isConnected == true

    @android.annotation.SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        // best-effort; SecurityException swallowed — the caller has already
        // checked BLUETOOTH_CONNECT and falls back gracefully on failure
        runCatching { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() }
        val s = device.createRfcommSocketToServiceRecord(SPP_UUID)
        s.connect()
        socket = s
        input = DataInputStream(s.inputStream)
        output = DataOutputStream(s.outputStream)
        initAdapter()
    }

    fun disconnect() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    private fun initAdapter() {
        send("ATZ", timeoutMs = 5000) // reset; slow clones take 3-4 s
        send("ATE0")       // echo off
        send("ATL0")       // linefeeds off
        send("ATS0")       // spaces off
        send("ATH0")       // headers off
        send("ATAT2")      // adaptive timing
        send("ATSP0")      // auto protocol
    }

    /**
     * Sends a PID request and returns the parsed value, or null on timeout/error.
     * @param timeoutMs response timeout
     */
    fun readPid(pid: ObdPid, timeoutMs: Int = 400): Double? {
        return try {
            val resp = send(pid.request, timeoutMs) ?: return null
            val line = resp
                .substringBefore("\r>")
                .trim()
            // pick the line containing the response prefix
            val payload = line.split("\r", "\n").firstOrNull { it.contains(pid.responsePrefix.replace(" ", "")) }
                ?: line
            pid.parse(payload)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Sends an AT/command line and returns the full response text (without prompt), or null.
     */
    private fun send(cmd: String, timeoutMs: Int = 2000): String? {
        val out = output ?: return null
        val ins = input ?: return null
        synchronized(this) {
            // drain any stale bytes from a previous slow response so it can't
            // poison the next command's result
            drainAvailable(ins)
            out.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
            out.flush()
            val sb = StringBuilder()
            val deadline = System.currentTimeMillis() + timeoutMs
            var result: String? = null
            while (System.currentTimeMillis() < deadline) {
                if (ins.available() > 0) {
                    val b = ins.read()
                    if (b == -1) {
                        result = sb.toString()
                        break
                    }
                    sb.append(b.toChar())
                    if (sb.endsWith(">")) {
                        result = sb.substring(0, sb.length - 1)
                        break
                    }
                } else {
                    Thread.sleep(20)
                }
            }
            if (result == null) result = sb.toString().ifEmpty { null }
            // mop up any bytes that trailed the response
            drainAvailable(ins)
            return result
        }
    }

    private fun drainAvailable(ins: DataInputStream) {
        try {
            var drained = 0
            while (ins.available() > 0 && drained < 256) {
                if (ins.read() == -1) break
                drained++
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
