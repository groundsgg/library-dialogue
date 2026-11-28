package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.definition.DialogueDefinition.Delivery
import java.util.UUID
import java.util.concurrent.CompletionStage

public fun interface OutcomeSink {
    @JvmRecord
    public data class OutcomeEvent(
        val eventId: UUID?,
        val milestone: String?,
        val delivery: Delivery?,
        val audienceId: String?,
        val hostGeneration: Long,
        val sessionId: UUID?,
        val nodeVisitId: Long,
        val payloadHash: String?,
    )

    public enum class OutcomeResult {
        ACKNOWLEDGED,
        UNAVAILABLE,
        UNCERTAIN,
    }

    /**
     * Delivers the identified milestone and reports acknowledged, unavailable or uncertain
     * delivery. Durable sinks must deduplicate by event identity before applying effects. Core
     * waits within its budget and ignores obsolete results; timeout/failure is not proof that
     * delivery did not occur.
     */
    public fun deliver(event: OutcomeEvent): CompletionStage<OutcomeResult>
}
