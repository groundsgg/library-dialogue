package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.runtime.DialogueFailure
import java.util.concurrent.CompletionStage

public fun interface OwnedResource {
    /**
     * Releases this acquired resource and acknowledges cleanup only when owned effects are gone. A
     * failed stage does not prove release. Implementations must fence later mutations and retain
     * responsibility for late work; callers must keep borrowed schedulers/services alive for
     * cleanup. Core deduplicates resource identity within its owner scope; this does not grant
     * callers a universal thread or idempotency guarantee for arbitrary host implementations.
     */
    public fun closeAsync(): CompletionStage<Void>

    /** Preparation failed after resources were acquired and cleanup could not be confirmed. */
    public class PreparationFailure(cause: Throwable?) :
        DialogueFailure("PREPARATION_CLEANUP_FAILED", cause)
}
