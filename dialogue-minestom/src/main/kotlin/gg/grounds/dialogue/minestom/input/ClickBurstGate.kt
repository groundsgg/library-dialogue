package gg.grounds.dialogue.minestom.input

import java.time.Duration

/** Quiet-period heuristic, not a claim to detect physical key release. */
public class ClickBurstGate(quiet: Duration) {
    private val quietNanos = quiet.toNanos()
    private var last = 0L
    private var seen = false

    init {
        require(quietNanos > 0) { "quiet" }
    }

    /** Seeds the quiet-period history at the supplied monotonic nanosecond reading. */
    public fun opened(now: Long) {
        last = now
        seen = true
    }

    /**
     * Returns true for a first sample or a quiet-enough gap, then records now even on rejection.
     * All readings must use one monotonic clock; this is a burst heuristic, not physical key
     * release.
     */
    public fun accept(now: Long): Boolean {
        val accept = !seen || now - last >= quietNanos
        last = now
        seen = true
        return accept
    }
}
