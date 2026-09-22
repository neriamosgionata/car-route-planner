package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimiterTest {

    @Test
    fun `first acquisition is immediate and an idle acquisition does not wait`() = runTest {
        var now = 0L
        val pauses = mutableListOf<Long>()
        val limiter = RateLimiter(minIntervalMs = 1000L, nowMs = { now }, pause = { ms -> pauses += ms })

        limiter.acquire()
        assertTrue("first acquisition must not pause", pauses.isEmpty())

        now = 60_000L
        limiter.acquire()
        assertTrue("idle acquisition must not pause", pauses.isEmpty())
    }

    @Test
    fun `repeated acquisitions never exceed one per second`() = runTest {
        var now = 0L
        val acquisitionTimes = mutableListOf<Long>()
        val limiter = RateLimiter(minIntervalMs = 1000L, nowMs = { now }, pause = { ms -> now += ms })

        repeat(5) {
            limiter.acquire()
            acquisitionTimes += now
        }

        assertEquals(0L, acquisitionTimes.first())
        for (i in 1 until acquisitionTimes.size) {
            val gap = acquisitionTimes[i] - acquisitionTimes[i - 1]
            assertTrue(
                "acquisition $i at ${acquisitionTimes[i]}ms only $gap ms after ${acquisitionTimes[i - 1]}ms",
                gap >= 1000L,
            )
        }
    }

    @Test
    fun `pause receives the deficit`() = runTest {
        var now = 0L
        val pauses = mutableListOf<Long>()
        val limiter = RateLimiter(
            minIntervalMs = 1000L,
            nowMs = { now },
            pause = { ms ->
                pauses += ms
                now += ms / 2
            },
        )

        limiter.acquire()
        limiter.acquire()
        assertEquals("full deficit when the clock did not move", listOf(1000L), pauses)

        limiter.acquire()
        assertEquals("half the first pause was credited", listOf(1000L, 1500L), pauses)
    }

    @Test
    fun `acquisitions resume once the clock passes the reserved slot`() = runTest {
        var now = 0L
        val pauses = mutableListOf<Long>()
        val limiter = RateLimiter(minIntervalMs = 1000L, nowMs = { now }, pause = { ms -> pauses += ms })

        limiter.acquire()
        now = 1000L
        limiter.acquire()
        assertTrue("clock already past the next slot: no pause", pauses.isEmpty())

        limiter.acquire()
        assertEquals("third acquisition is due one interval after the second", listOf(1000L), pauses)
    }

    @Test
    fun `default osrm client paces through the process-wide shared limiter`() = runTest {
        val client = com.mg4.routeplanner.data.net.OsrmClient(
            net = com.mg4.routeplanner.data.net.NetClient(),
            baseUrl = "https://example.invalid",
        )
        assertTrue(
            "a default OsrmClient must use RateLimiter.shared",
            client.rateLimiter === RateLimiter.shared,
        )
    }
}
