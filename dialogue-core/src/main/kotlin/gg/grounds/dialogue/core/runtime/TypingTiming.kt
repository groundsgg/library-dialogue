package gg.grounds.dialogue.core.runtime

import java.util.UUID

/**
 * Immutable typing phase in the injected DialogueScheduler nanoTime clock. Absolute timestamps may
 * be negative. Compare durations by subtraction, including across wrap.
 */
public class TypingTiming(
    /** Identity of the owning session. */
    @get:JvmName("sessionId") public val sessionId: UUID,
    /** Identity of this visit to the node. */
    @get:JvmName("nodeVisitId") public val nodeVisitId: Long,
    /** Captured render revision. */
    @get:JvmName("renderRevision") public val renderRevision: Long,
    /** Delay per grapheme in nanoseconds. */
    @get:JvmName("graphemeDelayNanos") public val graphemeDelayNanos: Long,
    /** Absolute entry timestamp in the injected monotonic clock; may be negative. */
    @get:JvmName("enteredNanos") public val enteredNanos: Long,
    /** Absolute end timestamp in the injected monotonic clock; may be negative or wrapped. */
    @get:JvmName("endNanos") public val endNanos: Long,
) {

    /**
     * Returns the nonnegative signed difference from now to endNanos in the same monotonic clock.
     * Long subtraction follows wrapping clock semantics; this does not read or advance the clock.
     */
    public fun remainingNanos(now: Long): Long = (endNanos - now).coerceAtLeast(0)
}
