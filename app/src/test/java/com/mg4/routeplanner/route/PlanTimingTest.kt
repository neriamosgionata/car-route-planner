package com.mg4.routeplanner.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTimingTest {

    @Test
    fun `marks report exact stage durations and total`() {
        var now = 0L
        val timing = PlanTiming { now }
        now = 100
        timing.mark("route")
        now = 250
        timing.mark("weather")
        val line = timing.summary(tag = "plan", endMs = 400)

        assertEquals(
            "plan-timing tag=plan total=400ms route=150ms weather=150ms unattributed=100ms ocm=0",
            line,
        )
    }

    @Test
    fun `repeated stage keys aggregate`() {
        var now = 0L
        val timing = PlanTiming { now }
        now = 10; timing.mark("stage2-net")
        now = 20; timing.mark("stage2-eval")
        now = 30; timing.mark("stage2-net")
        now = 40; timing.mark("stage2-eval")

        val line = timing.summary(tag = "plan", endMs = 40)
        assertTrue(line, line.contains("stage2-net=20ms"))
        assertTrue(line, line.contains("stage2-eval=10ms"))
        assertTrue(line, line.contains("unattributed=10ms"))
    }

    @Test
    fun `no marks report the whole run as unattributed`() {
        var now = 0L
        val timing = PlanTiming { now }
        now = 50
        val line = timing.summary(tag = "replan", endMs = 50, ocmCalls = 3)

        assertTrue(line, line.contains("tag=replan"))
        assertTrue(line, line.contains("total=50ms"))
        assertTrue(line, line.contains("unattributed=50ms"))
        assertTrue(line, line.contains("ocm=3"))
    }

    @Test
    fun `nested overlays are reported without changing unattributed time`() {
        var now = 0L
        val timing = PlanTiming { now }
        now = 10; timing.mark("simulate")
        now = 50
        val value = timing.overlay("elevation-fetch") {
            now = 90
            42
        }
        now = 120; timing.mark("source")

        val line = timing.summary(tag = "plan", endMs = 120)
        assertEquals(42, value)
        assertTrue(line, line.contains("simulate=110ms"))
        assertTrue(line, line.contains("elevation-fetch*=40ms"))
        assertTrue(line, line.contains("unattributed=10ms"))
    }

    @Test
    fun `a summary is stable no matter how often the clock is read`() {
        var now = 0L
        val timing = PlanTiming { now }
        now = 5; timing.mark("simulate")
        now = 15; timing.mark("source")
        now = 35; timing.mark("rank")

        val once = timing.summary(tag = "plan")
        now = 80
        val twice = timing.summary(tag = "plan")
        assertEquals(once, twice)
        assertTrue(once, once.contains("total=35ms"))
    }
}
