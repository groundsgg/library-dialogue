package gg.grounds.dialogue.minestom.internal

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.minestom.MinestomDialogueMessageEvent
import gg.grounds.dialogue.minestom.MinestomDialogueMessageInterruption
import gg.grounds.dialogue.minestom.MinestomDialogueMessageInterruption.Reason
import gg.grounds.dialogue.minestom.MinestomDialogueMessageListener
import gg.grounds.dialogue.minestom.MinestomDialogueSpeechListener
import java.util.UUID

/** Owns only callback receipts; audio and motion remain the application's responsibility. */
internal class SessionMessageObserver(listener: MinestomDialogueSpeechListener) {
    private val listener = listener as? MinestomDialogueMessageListener

    class RevealReceipt(val before: DialogueView) {
        var accepted: Boolean? = null
        var presented: MinestomDialogueMessageEvent? = null
        var effective: String? = null

        fun matches(value: DialogueView): Boolean =
            value.sessionId == before.sessionId &&
                value.nodeVisitId == before.nodeVisitId &&
                value.nodeId == before.nodeId &&
                value.contentPin == before.contentPin
    }

    private data class Visit(val session: UUID, val visit: Long, val node: String)

    private fun visit(view: DialogueView) = Visit(view.sessionId, view.nodeVisitId, view.nodeId)

    private var seen: Visit? = null
    private var suppressed: Visit? = null
    private var active: MinestomDialogueMessageEvent? = null
    private var disabled = false
    private var terminal = false

    val hasListener: Boolean
        get() = listener != null

    fun replacing(view: DialogueView) {
        val previous = active?.view ?: return
        if (visit(previous) == visit(view) && previous.renderRevision != view.renderRevision) {
            stop(Reason.CONTENT_REPLACED)
        }
    }

    fun presented(
        event: MinestomDialogueMessageEvent,
        effective: String?,
    ) {
        if (listener == null || disabled || terminal) return
        if (effective != "npc") {
            stop(Reason.PRESENTATION_FALLBACK)
            return
        }
        val id = visit(event.view)
        if (seen != id) {
            stop(Reason.CONTENT_REPLACED)
            if (disabled) return
            seen = id
            suppressed = null
        }
        if (active != null || suppressed == id) return
        active = event
        try {
            listener.onMessagePresented(event)
        } catch (_: Throwable) {
            stop(Reason.LISTENER_FAILED)
            disabled = true
        }
    }

    fun interrupt(view: DialogueView, reason: Reason) {
        val id = visit(view)
        if (seen != null && seen != id) return
        seen = id
        suppressed = id
        stop(reason)
    }

    fun stop(reason: Reason, terminal: Boolean = false) {
        if (this.terminal) return
        if (terminal) this.terminal = true
        val message = active ?: return
        active = null
        suppressed = visit(message.view)
        try {
            listener?.onMessageInterrupted(MinestomDialogueMessageInterruption(message, reason))
        } catch (_: Throwable) {
            disabled = true
        }
    }
}
