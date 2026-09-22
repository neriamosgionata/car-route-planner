package com.mg4.routeplanner.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdPidTest {

    @Test
    fun `RPM decodes two bytes over four`() {
        assertEquals(1726.0, ObdPid.RPM.parse("41 0C 1A F8")!!, 1e-9)
    }

    @Test
    fun `single-byte PIDs decode directly`() {
        assertEquals(120.0, ObdPid.SPEED.parse("41 0D 78")!!, 1e-9)
        assertEquals(120.0, ObdPid.COOLANT.parse("41 05 78")!!, 1e-9)
        assertEquals(64.0, ObdPid.FUEL_LEVEL.parse("41 2F 40")!!, 1e-9)
    }

    @Test
    fun `voltage PIDs decode over one thousand`() {
        assertEquals(1.344, ObdPid.VOLTAGE.parse("41 42 05 40")!!, 1e-9)
        assertEquals(0.352, ObdPid.BATTERY_VOLTAGE.parse("41 5E 01 60")!!, 1e-9)
    }

    @Test
    fun `battery current uses the offset-binary convention`() {
        assertEquals(0.0, ObdPid.BATTERY_CURRENT.parse("41 5F 80 00")!!, 1e-9)
        assertEquals(-100.0, ObdPid.BATTERY_CURRENT.parse("41 5F 58 F0")!!, 1e-9)
        assertEquals(100.0, ObdPid.BATTERY_CURRENT.parse("41 5F A7 10")!!, 1e-9)
    }

    @Test
    fun `battery temp subtracts forty`() {
        assertEquals(20.0, ObdPid.BATTERY_TEMP.parse("41 5C 3C")!!, 1e-9)
    }

    @Test
    fun `MG4 SoC candidates decode`() {
        assertEquals(52.3, ObdPid.SOC_MG4_A.parse("62 0A01 02 0B")!!, 1e-9)
        assertEquals(52.3, ObdPid.SOC_MG4_C.parse("62 0A04 02 0B")!!, 1e-9)
        assertEquals(82.0, ObdPid.SOC_MG4_B.parse("62 0B01 52")!!, 1e-9)
    }

    @Test
    fun `prefix mismatch returns null`() {
        assertNull(ObdPid.SPEED.parse("41 0C 78"))
        assertNull(ObdPid.SOC_MG4_A.parse("41 0D 78"))
    }

    @Test
    fun `short payload returns null`() {
        assertNull(ObdPid.RPM.parse("41 0C 1A"))
        assertNull(ObdPid.VOLTAGE.parse("41 42 05"))
    }

    @Test
    fun `non-hex payload returns null`() {
        assertNull(ObdPid.SPEED.parse("41 0D ZZ"))
        assertNull(ObdPid.RPM.parse("41 0C GG HH"))
    }

    @Test
    fun `trailing bytes are ignored`() {
        assertEquals(120.0, ObdPid.SPEED.parse("41 0D 78 99 AA")!!, 1e-9)
    }

    @Test
    fun `whitespace differences do not matter`() {
        assertEquals(120.0, ObdPid.SPEED.parse("410D78")!!, 1e-9)
        assertEquals(120.0, ObdPid.SPEED.parse(" 41 0D 78 ")!!, 1e-9)
    }
}
