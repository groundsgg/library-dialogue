package gg.grounds.dialogue.core.runtime

import java.util.UUID

public sealed interface DialogueInput {
    @JvmRecord
    public data class InputStamp(
        val sessionId: UUID?,
        val renderRevision: Long,
        val impulseId: Long,
    )

    /**
     * A missing stamp is INVALID on an active owner; a nullable choice ID remains representable.
     */
    @JvmRecord
    public data class Select(val stamp: InputStamp?, val choiceId: String?) : DialogueInput

    /** A missing stamp is INVALID; a null choice ID supports plain Continue/reveal. */
    @JvmRecord
    public data class Confirm(val stamp: InputStamp?, val choiceId: String?) : DialogueInput

    @JvmRecord
    public data class RevealFinished(val sessionId: UUID?, val renderRevision: Long) : DialogueInput

    @JvmRecord public data class Cancel(val reason: DialogueEndReason?) : DialogueInput
}
