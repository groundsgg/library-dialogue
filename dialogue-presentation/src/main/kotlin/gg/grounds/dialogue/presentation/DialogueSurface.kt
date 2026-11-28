package gg.grounds.dialogue.presentation

import gg.grounds.dialogue.core.port.OwnedResource
import gg.grounds.dialogue.core.runtime.CancellationToken
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** An open surface is hidden until its first frame. Close prevents all later mutations. */
public fun interface DialogueSurface {
    /**
     * The attempted frame committed no owned output, input or resource mutation. Previously
     * acknowledged output remains usable. Emit only after validation proves this contract;
     * ordinary/partial writes, acquisition failures, cancellation and timeouts are not rejections.
     * The guarantee belongs to the enclosing frame operation. A child callback's rejection does not
     * certify an enclosing frame which has already mutated owned state; that enclosing frame must
     * report an ordinary failure instead. Core retains authority over failed rendering.
     */
    public class FrameRejected(message: String) : IllegalArgumentException(message)

    @JvmRecord
    public data class SurfaceContext(
        val sessionId: UUID,
        val audienceId: String,
        val hostGeneration: Long,
        val surfaceKey: String,
        val profilePin: String,
        val cancellation: CancellationToken,
        val generation: Long,
        val deadlineNanos: Long,
        val preferences: PresentationPreferences,
        val cleanupBudget: Duration,
    ) {
        init {
            require(!cleanupBudget.isNegative && !cleanupBudget.isZero) { "cleanupBudget" }
        }

        public constructor(
            sessionId: UUID,
            audienceId: String,
            hostGeneration: Long,
            surfaceKey: String,
            profilePin: String,
            cancellation: CancellationToken,
            generation: Long,
            deadlineNanos: Long,
            preferences: PresentationPreferences,
        ) : this(
            sessionId,
            audienceId,
            hostGeneration,
            surfaceKey,
            profilePin,
            cancellation,
            generation,
            deadlineNanos,
            preferences,
            Duration.ofSeconds(30),
        )

        public constructor(
            sessionId: UUID,
            audienceId: String,
            hostGeneration: Long,
            surfaceKey: String,
            profilePin: String,
            cancellation: CancellationToken,
            generation: Long,
            deadlineNanos: Long,
        ) : this(
            sessionId,
            audienceId,
            hostGeneration,
            surfaceKey,
            profilePin,
            cancellation,
            generation,
            deadlineNanos,
            PresentationPreferences.defaults(),
        )
    }

    public interface SurfaceHandle : OwnedResource {
        /**
         * Acknowledges this frame's owned output. [FrameRejected] proves no owned mutation and
         * permits reuse of the prior acknowledged presentation; other failures make no such
         * guarantee. Observers recognize that marker only through standard completion/execution
         * wrappers, never through an arbitrary failure's cause chain.
         */
        public fun replace(frame: WidgetFrame): CompletionStage<Void>

        /**
         * Acknowledges a preference change on the existing surface without implying a frame write.
         * The default completes immediately without effects. Implementations must preserve their
         * close fence; a failed configuration does not certify that previously acknowledged output
         * is intact.
         */
        public fun configure(preferences: PresentationPreferences): CompletionStage<Void> =
            CompletableFuture.completedFuture(null)
    }

    /**
     * Acquires a surface handle hidden when opened, using borrowed context dependencies. A first
     * frame write may make output or effects visible before its acknowledgement settles and may
     * partially commit before failing; only FrameRejected proves no owned mutation. The owner
     * closes late acquisitions after shutdown. Failed preparation must release partial work or
     * report OwnedResource.PreparationFailure. The token and monotonic deadline bound admission,
     * not proof that external work was cancelled.
     */
    public fun open(context: SurfaceContext): CompletionStage<SurfaceHandle>
}
