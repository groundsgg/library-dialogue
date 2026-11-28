package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.port.ActionHandler.ActionRef
import java.util.UUID

public class DialogueEnd(
    /** Session identity; null where no session identity is available. */
    @get:JvmName("sessionId") public val sessionId: UUID?,
    /** Terminal reason, or null when no reason is available. */
    @get:JvmName("reason") public val reason: DialogueEndReason?,
    pendingActions: List<ActionRef>,
) {
    /** Unmodifiable snapshot of pending action references. */
    @get:JvmName("pendingActions")
    public val pendingActions: List<ActionRef> = java.util.List.copyOf(pendingActions)

    override fun equals(other: Any?): Boolean =
        other is DialogueEnd &&
            sessionId == other.sessionId &&
            reason == other.reason &&
            pendingActions == other.pendingActions

    override fun hashCode(): Int {
        var hash = (sessionId?.hashCode() ?: 0)
        hash = 31 * hash + (reason?.hashCode() ?: 0)
        hash = 31 * hash + pendingActions.hashCode()
        return hash
    }

    override fun toString(): String =
        "DialogueEnd[sessionId=$sessionId, reason=$reason, pendingActions=$pendingActions]"
}
