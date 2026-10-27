package com.mg4.routeplanner.route

/**
 * Ordered stage timing for one planner run (R1/R3).
 *
 * Stages are opened by [mark] and closed by the next mark, so the planner bills
 * each interval to the work that opened it. Work that nests inside a stage
 * (elevation fetch, profile build) is recorded with [overlay] as a nested
 * duration: it is reported on the same line, but it is a subset of the parent
 * stage and never counts twice, so `unattributed` stays "total minus the
 * top-level stages".
 *
 * Pure by design: the clock is injected so JVM tests can pin exact durations
 * (`RateLimiter` precedent).
 */
class PlanTiming(private val nowMs: () -> Long) {

    private val startMs = nowMs()
    private val stages = LinkedHashMap<String, Long>()
    private val nested = LinkedHashMap<String, Long>()
    private var lastMs = startMs
    private var openStage: String? = null

    /** Opens [stage]; the previous stage's interval ends here. */
    fun mark(stage: String) {
        val now = nowMs()
        close(now)
        openStage = stage
        lastMs = now
        if (stage !in stages) stages[stage] = 0L
    }

    /** Measures [block] as a nested overlay of the currently open stage. */
    fun <T> overlay(stage: String, block: () -> T): T {
        val start = nowMs()
        try {
            return block()
        } finally {
            nested[stage] = (nested[stage] ?: 0L) + (nowMs() - start).coerceAtLeast(0L)
        }
    }

    /** Suspending variant of [overlay] for network work. */
    suspend fun <T> overlaySuspend(stage: String, block: suspend () -> T): T {
        val start = nowMs()
        try {
            return block()
        } finally {
            nested[stage] = (nested[stage] ?: 0L) + (nowMs() - start).coerceAtLeast(0L)
        }
    }

    /** Freezes the first rendered summary so a second call cannot inflate the total. */
    private var rendered: String? = null

    /**
     * Closes the open stage and renders one line for the debug log and tests:
     * `plan-timing tag=<tag> total=<n>ms <stage>=<n>ms… unattributed=<n>ms ocm=<n>`.
     * Nested entries carry a `*` suffix and are subsets of their parent stage.
     */
    fun summary(
        tag: String,
        endMs: Long = nowMs(),
        ocmCalls: Int = 0,
        road: String? = null,
        used: String? = null,
        fallback: Int = 0,
    ): String {
        rendered?.let { return it }
        close(endMs)
        val total = (endMs - startMs).coerceAtLeast(0L)
        val attributed = stages.values.sum()
        val unattributed = (total - attributed).coerceAtLeast(0L)
        val topLevel = stages.entries.joinToString(" ") { (stage, ms) -> "$stage=${ms}ms" }
        val nestedBody = nested.entries.joinToString(" ") { (stage, ms) -> "$stage*=${ms}ms" }
        val body = listOf(topLevel, nestedBody).filter { it.isNotEmpty() }.joinToString(" ")
        val roadBody = listOfNotNull(
            road?.let { "road=$it" },
            used?.let { "used=$it" },
            "fallback=$fallback".takeIf { fallback > 0 },
        ).joinToString(" ")
        val tail = listOf(body, roadBody).filter { it.isNotEmpty() }.joinToString(" ")
        return "plan-timing tag=$tag total=${total}ms $tail unattributed=${unattributed}ms ocm=$ocmCalls"
            .also { rendered = it }
    }

    private fun close(nowMs: Long) {
        val stage = openStage ?: return
        stages[stage] = (stages[stage] ?: 0L) + (nowMs - lastMs).coerceAtLeast(0L)
        lastMs = nowMs
        openStage = null
    }
}
