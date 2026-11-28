package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.runtime.CancellationToken
import gg.grounds.dialogue.core.runtime.DialogueFailure
import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.core.runtime.RuntimeOptions
import gg.grounds.dialogue.core.runtime.TypingTiming
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletionStage

public fun interface DialogueRenderer {
    /** A rejected reconfiguration has left the previous presentation intact. */
    public open class ReconfigurationRejected : DialogueFailure {
        private val activePreferences: PresentationPreferences?

        public constructor(code: String, cause: Throwable?) : this(code, cause, null)

        public constructor(
            code: String,
            cause: Throwable?,
            activePreferences: PresentationPreferences?,
        ) : super(code, cause) {
            this.activePreferences = activePreferences
        }

        /**
         * Returns the preferences known to remain active after this rejection, or null when the
         * caller should retain its previous preferences. It does not certify an ordinary failed
         * handoff.
         */
        public open fun activePreferences(): PresentationPreferences? = activePreferences
    }

    @JvmRecord
    public data class PresentationRequest(
        val sessionId: UUID,
        val audienceId: String,
        val hostGeneration: Long,
        val preferences: PresentationPreferences,
        val cancellation: CancellationToken,
        val deadlineNanos: Long,
        val budgets: RuntimeOptions.Budgets,
    ) {
        public constructor(
            sessionId: UUID,
            audienceId: String,
            hostGeneration: Long,
            preferences: PresentationPreferences,
            cancellation: CancellationToken,
            deadlineNanos: Long,
        ) : this(
            sessionId,
            audienceId,
            hostGeneration,
            preferences,
            cancellation,
            deadlineNanos,
            RuntimeOptions.Budgets(
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                Duration.ofSeconds(30),
            ),
        )
    }

    public interface PresentationHandle : OwnedResource {
        /**
         * Acknowledges publication of the supplied semantic view. Implementations may coalesce
         * pending views and acknowledge a later view satisfying that publication; the Core snapshot
         * can advance before this stage settles. Failure is bounded by Core and can terminate the
         * session. The timing overload supplies the same monotonic reveal clock; its default
         * delegates to replace. The handle owns output and must fence writes after close; observer
         * cancellation does not close it.
         */
        public fun replace(view: DialogueView): CompletionStage<Void>

        /**
         * Acknowledges publication of the supplied semantic view. Implementations may coalesce
         * pending views and acknowledge a later view satisfying that publication; the Core snapshot
         * can advance before this stage settles. Failure is bounded by Core and can terminate the
         * session. The timing overload supplies the same monotonic reveal clock; its default
         * delegates to replace. The handle owns output and must fence writes after close; observer
         * cancellation does not close it.
         */
        public fun replace(
            view: DialogueView,
            timing: Optional<TypingTiming>,
        ): CompletionStage<Void> = replace(view)

        /**
         * Invalidates optional typing feedback without acknowledging a frame. The default does
         * nothing; Core isolates exceptions from this notification so they cannot skip terminal
         * cleanup.
         */
        public fun invalidateTyping(): Unit = Unit

        /**
         * Acknowledges a presentation handoff to the requested preferences. ReconfigurationRejected
         * must prove that the prior presentation remains usable; ordinary failure or timeout makes
         * no such guarantee. The handle owns candidate cleanup, including resources acquired after
         * cancellation.
         */
        public fun reconfigure(preferences: PresentationPreferences): CompletionStage<Void>
    }

    /**
     * Acquires a presentation handle using borrowed request dependencies and an absolute monotonic
     * preparation deadline. No initial semantic frame is implied. Core owns a returned handle and
     * closes late acquisitions after shutdown. Failed preparation must clean partial resources or
     * report OwnedResource.PreparationFailure when release cannot be confirmed.
     */
    public fun prepare(request: PresentationRequest): CompletionStage<PresentationHandle>
}
