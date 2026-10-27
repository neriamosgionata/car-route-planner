package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.RoadModeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadModeTest {

    @Test
    fun `each mode maps to its profile and exclusion`() {
        assertEquals("car", RoadMode.BOTH.profile)
        assertEquals(null, RoadMode.BOTH.exclude)
        assertEquals("highway", RoadMode.HIGHWAY.profile)
        assertEquals(null, RoadMode.HIGHWAY.exclude)
        assertEquals("car", RoadMode.NORMAL.profile)
        assertEquals("motorway", RoadMode.NORMAL.exclude)
    }

    @Test
    fun `unknown persisted values fall back to both`() {
        assertEquals(RoadMode.BOTH, RoadModeStore.parse(null))
        assertEquals(RoadMode.BOTH, RoadModeStore.parse("motorway+lite"))
        assertEquals(RoadMode.HIGHWAY, RoadModeStore.parse("HIGHWAY"))
        assertEquals(RoadMode.NORMAL, RoadModeStore.parse("NORMAL"))
    }

    @Test
    fun `labels cover every mode`() {
        assertTrue(RoadMode.entries.all { RoadModeStore.label(it).isNotBlank() })
        assertEquals(3, RoadMode.entries.map { RoadModeStore.label(it) }.toSet().size)
    }

    @Test
    fun `the fallback notice names the failed mode only on mismatch`() {
        assertNull(RoadModeStore.notice(RoadMode.BOTH, RoadMode.BOTH))
        assertNull(RoadModeStore.notice(RoadMode.HIGHWAY, RoadMode.HIGHWAY))
        val notice = RoadModeStore.notice(RoadMode.HIGHWAY, RoadMode.BOTH)
        assertTrue("notice=$notice", notice!!.contains("Highway"))
    }
}
