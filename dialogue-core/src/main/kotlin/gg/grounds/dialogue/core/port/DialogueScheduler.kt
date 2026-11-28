package gg.grounds.dialogue.core.port

import java.time.Duration

/** Host-owned monotonic clock and scheduler, kept alive until cleanup completes. */
public interface DialogueScheduler {
    /**
     * Admits an owner command using the host scheduler. Implementations define execution affinity
     * and may execute inline; rejection is reported by throwing. Core serializes owner work, but
     * external CompletionStage observers do not thereby acquire host-thread affinity.
     */
    public fun execute(command: Runnable)

    /**
     * Schedules a callback after the supplied delay and returns a cancellation handle. Use the same
     * clock as nanoTime for runtime budgets. Cancellation must prevent pending work where possible;
     * it cannot undo an already executing callback, so owners retain freshness fences.
     */
    public fun schedule(delay: Duration, command: Runnable): ScheduledTask

    /**
     * Returns a monotonic nanosecond reading with an arbitrary origin, not wall-clock time. Runtime
     * deadlines use wrapping Long addition and differences; readings and deadlines must come from
     * the same clock and durations must remain within the signed difference range.
     */
    public fun nanoTime(): Long

    public fun interface ScheduledTask {
        /**
         * Cancels pending execution where the host scheduler permits it. A callback already
         * admitted or running may still finish; cancellation does not acknowledge release of
         * resources it owns.
         */
        public fun cancel()
    }
}
