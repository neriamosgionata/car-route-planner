package com.mg4.routeplanner.data.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Minimum-interval request limiter (KTD2): at most one acquisition per
 * [minIntervalMs] across all callers, by default 1 req/s — the public OSRM
 * demo policy. [RateLimiter.shared] is process-wide, so concurrent phone and
 * background planner instances spend the same budget.
 *
 * Pure logic: the clock and the pause primitive are injectable and JVM tests
 * drive it with a fake clock. The mutex reserves each caller's slot before it
 * suspends, so concurrent callers queue behind one another instead of
 * bursting; a caller cancelled while paused still consumes its reservation
 * (conservative: the rate is never exceeded).
 *
 * `open` so tests can record acquisitions.
 */
open class RateLimiter(
    private val minIntervalMs: Long = 1000L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private var nextAllowedMs = 0L

    /** Suspends until this caller may issue its request. */
    open suspend fun acquire() {
        val waitMs = mutex.withLock {
            val now = nowMs()
            val wait = (nextAllowedMs - now).coerceAtLeast(0L)
            nextAllowedMs = maxOf(now + minIntervalMs, nextAllowedMs + minIntervalMs)
            wait
        }
        if (waitMs > 0L) pause(waitMs)
    }

    companion object {
        /** process-wide budget shared by every OSRM client instance */
        val shared = RateLimiter()
    }
}
