package gg.grounds.dialogue.testkit

import gg.grounds.dialogue.core.port.OutcomeSink
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Acknowledges and records events without applying gameplay side effects. */
public class RecordingOutcomeSink : OutcomeSink {
    private val events = ArrayList<OutcomeSink.OutcomeEvent>()

    /**
     * Records the supplied event under the sink monitor and immediately returns ACKNOWLEDGED. No
     * gameplay effect or durable deduplication is applied; repeated deliveries remain observable.
     */
    @Synchronized
    override fun deliver(
        event: OutcomeSink.OutcomeEvent
    ): CompletionStage<OutcomeSink.OutcomeResult> {
        events.add(event)
        return CompletableFuture.completedFuture(OutcomeSink.OutcomeResult.ACKNOWLEDGED)
    }

    /**
     * Returns an unmodifiable snapshot of delivered events under the recorder monitor; later
     * deliveries are visible only to a subsequent call and no gameplay effects are applied.
     */
    @Synchronized
    public fun events(): List<OutcomeSink.OutcomeEvent> = java.util.List.copyOf(events)
}
