package io.github.roboflare.roboparty.android

/**
 * Drops updates that arrive faster than [intervalMs] of the carrier's own timeline.
 *
 * The clock is passed in by the caller (payload timestamps) rather than read from the
 * wall clock, so the gate is deterministic in virtual-time tests, and `Flow.sample` is
 * avoided because its internal ticker would never let `advanceUntilIdle()` finish.
 */
internal class RenderThrottle(
    private val intervalMs: Long,
) {
    private var lastEmitMs: Long? = null

    fun shouldRender(nowMs: Long): Boolean {
        // A zero timestamp marks the initial/empty value; render it without spending the
        // interval budget so the first real frame is never throttled away.
        if (nowMs <= 0L) return true
        val previous = lastEmitMs
        if (previous != null && nowMs - previous < intervalMs) return false
        lastEmitMs = nowMs
        return true
    }
}
