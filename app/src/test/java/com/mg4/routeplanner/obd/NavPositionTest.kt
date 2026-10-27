package com.mg4.routeplanner.obd

import com.mg4.routeplanner.location.NavLocationService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavPositionTest {

    @Test
    fun `a fresh fix is live`() {
        assertTrue(NavLocationService.isNavFixLive(nowMs = 100_000L, fixTimeMs = 95_000L))
    }

    @Test
    fun `a fix at exactly the budget edge is still live`() {
        assertTrue(
            NavLocationService.isNavFixLive(
                nowMs = 100_000L,
                fixTimeMs = 100_000L - NavLocationService.MAX_FIX_AGE_MS,
            ),
        )
    }

    @Test
    fun `a fix past the budget is stale`() {
        assertFalse(
            NavLocationService.isNavFixLive(
                nowMs = 100_000L,
                fixTimeMs = 100_000L - NavLocationService.MAX_FIX_AGE_MS - 1L,
            ),
        )
    }

    @Test
    fun `a never-received fix is stale`() {
        assertFalse(NavLocationService.isNavFixLive(nowMs = 100_000L, fixTimeMs = 0L))
    }
}
