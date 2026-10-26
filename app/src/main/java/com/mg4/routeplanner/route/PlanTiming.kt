package com.mg4.routeplanner.route

/**
 * Ordered stage timing for one planner run (R1/R3).
 *
 * Every [mark] closes the interval opened by the previous mark, so the ledger
 * needs no overlap model: the planner evaluates stages sequentially. Repeated
 * keys aggregate, and [summary] reports the total from construction to the end,
 * the stages in first-seen order, the unattributed remainder, and the OCM call
 * count for the run.
 *
 * Pure by design: the clock is injected so JVM tests can pin exact durations
 * (`RateLimiter` precedent).
 */
class PlanTiming(private val nowMs: () -> Long) {

    private val startMs = nowMs()
    private val stages = LinkedHashMap<String, Long>()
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

    /** Freezes the first rendered summary so a second call cannot inflate the total. */
    private var rendered: String? = null

    /**
     * Closes the open stage and renders one line for the debug log and tests:
     * `plan-timing tag=<tag> total=<n>ms <stage>=<n>ms… unattributed=<n>ms ocm=<n>`.
     */
    fun summary(tag: String, endMs: Long = nowMs(), ocmCalls: Int = 0): String {
        rendered?.let { return it }
        close(endMs)
        val total = (endMs - startMs).coerceAtLeast(0L)
        val attributed = stages.values.sum()
        val unattributed = (total - attributed).coerceAtLeast(0L)
        val body = stages.entries.joinToString(" ") { (stage, ms) -> "$stage=${ms}ms" }
        return "plan-timing tag=$tag total=${total}ms $body unattributed=${unattributed}ms ocm=$ocmCalls"
            .also { rendered = it }
    }

    private fun close(nowMs: Long) {
        val stage = openStage ?: return
        stages[stage] = (stages[stage] ?: 0L) + (nowMs - lastMs).coerceAtLeast(0L)
        lastMs = nowMs
        openStage = null
    }
}
