package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.runtime.CancellationToken
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

public fun interface ActorPort {
    public class ActorRequest(
        /** Session identity, or null when absent. */
        @get:JvmName("sessionId") public val sessionId: UUID?,
        /** Host-supplied audience identity, or null when absent. */
        @get:JvmName("audienceId") public val audienceId: String?,
        /** Host-supplied connection generation. */
        @get:JvmName("hostGeneration") public val hostGeneration: Long,
        speakerIds: Set<String>,
        /** Preparation cancellation token, or null when absent. */
        @get:JvmName("cancellation") public val cancellation: CancellationToken?,
        /** Absolute deadline in the host monotonic clock, in nanoseconds. */
        @get:JvmName("deadlineNanos") public val deadlineNanos: Long,
    ) {
        /** Unmodifiable snapshot of host speaker IDs to prepare. */
        @get:JvmName("speakerIds")
        public val speakerIds: Set<String> = java.util.Set.copyOf(speakerIds)

        override fun equals(other: Any?): Boolean =
            other is ActorRequest &&
                sessionId == other.sessionId &&
                audienceId == other.audienceId &&
                hostGeneration == other.hostGeneration &&
                speakerIds == other.speakerIds &&
                cancellation == other.cancellation &&
                deadlineNanos == other.deadlineNanos

        override fun hashCode(): Int {
            var hash = (sessionId?.hashCode() ?: 0)
            hash = 31 * hash + (audienceId?.hashCode() ?: 0)
            hash = 31 * hash + hostGeneration.hashCode()
            hash = 31 * hash + speakerIds.hashCode()
            hash = 31 * hash + (cancellation?.hashCode() ?: 0)
            hash = 31 * hash + deadlineNanos.hashCode()
            return hash
        }

        override fun toString(): String =
            "ActorRequest[sessionId=$sessionId, audienceId=$audienceId, hostGeneration=$hostGeneration, speakerIds=$speakerIds, cancellation=$cancellation, deadlineNanos=$deadlineNanos]"
    }

    @JvmRecord
    public data class ActorCue(
        val speaker: String?,
        val gesture: String?,
        val nodeVisitId: Long,
        val cueId: String?,
    )

    public interface ActorHandle : OwnedResource {
        /** Publish the prepared personal actor once before any node effects or cues. */
        public fun activate(): CompletionStage<Void> = CompletableFuture.completedFuture(null)

        /**
         * Acknowledges a cue for the given node visit after activation. Cue failure is observed by
         * Core; the handle retains cleanup ownership. Callback completion need not occur on an
         * owner thread.
         */
        public fun cue(cue: ActorCue): CompletionStage<Void>
    }

    /**
     * Acquires a session-owned actor handle, initially unpublished. Honor the request token and
     * monotonic preparation deadline. Core activates an accepted handle before node effects/cues
     * and closes a handle returned after shutdown. A failed preparation must release partial work;
     * use OwnedResource.PreparationFailure when release cannot be confirmed.
     */
    public fun prepare(request: ActorRequest): CompletionStage<ActorHandle>
}
