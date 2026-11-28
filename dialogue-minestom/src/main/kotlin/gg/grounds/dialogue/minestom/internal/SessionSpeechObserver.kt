package gg.grounds.dialogue.minestom.internal

import gg.grounds.dialogue.core.port.DialogueScheduler
import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.runtime.TypingTiming
import gg.grounds.dialogue.core.text.Graphemes
import gg.grounds.dialogue.minestom.MinestomDialogueSpeechBeginEvent
import gg.grounds.dialogue.minestom.MinestomDialogueSpeechEvent
import gg.grounds.dialogue.minestom.MinestomDialogueSpeechListener
import gg.grounds.dialogue.minestom.MinestomDialogueTimedSpeechListener
import gg.grounds.dialogue.minestom.MinestomSpeakerBinding

/**
 * Speech notifications and progress, called by the session at its existing owner-queue positions.
 * The session captures candidates before queuing and gates presentation on current successful ACKs.
 * The borrowed clock is read only inside the timed-begin predicate; this observer owns no scheduled
 * work or resources. Listener failures preserve their distinct begin/reveal reset ordering.
 */
internal class SessionSpeechObserver(
    listener: MinestomDialogueSpeechListener,
    private val clock: DialogueScheduler,
) {
    private val speechListener = listener
    private val timedSpeechListener = speechListener as? MinestomDialogueTimedSpeechListener
    private var speechEnabled = speechListener !== MinestomDialogueSpeechListener.NO_OP
    private var speechActive = false
    private var speechIdentity: Identity? = null
    private var speechRevealed = 0
    private var speechGraphemes: List<String> = emptyList()
    private var speechTerminalDelivered = false

    data class Identity(
        val sessionId: java.util.UUID,
        val nodeVisitId: Long,
        val nodeId: String,
        val localeTag: String,
        val text: String,
        val role: String,
        val speaker: MinestomSpeakerBinding,
    )

    private var speechBegun: Identity? = null
    private var speechBeginRevision = Long.MIN_VALUE

    val enabled: Boolean
        get() = speechEnabled

    val hasTimedListener: Boolean
        get() = timedSpeechListener != null

    val hasListener: Boolean
        get() = speechListener !== MinestomDialogueSpeechListener.NO_OP

    val terminalDelivered: Boolean
        get() = speechTerminalDelivered

    fun observeCandidate(value: DialogueView, candidate: Identity?, effective: String?) {
        val reason =
            when {
                value.state() != DialogueView.State.REVEALING ->
                    MinestomDialogueSpeechListener.StopReason.PAUSED
                effective != "npc" || candidate == null ->
                    MinestomDialogueSpeechListener.StopReason.PRESENTATION_FALLBACK
                speechIdentity != null && speechIdentity != candidate ->
                    MinestomDialogueSpeechListener.StopReason.CONTENT_REPLACED
                else -> null
            }
        if (reason != null) stop(reason)
        if (candidate == null || effective != "npc" || speechIdentity != candidate) {
            resetProgress()
        }
    }

    /** Progress resets deliberately retain the timed-begin identity/revision receipt. */
    fun resetProgress() {
        speechIdentity = null
        speechRevealed = 0
        speechGraphemes = emptyList()
    }

    fun observePresented(
        value: DialogueView,
        candidate: Identity,
        effective: String?,
        suppressed: Boolean,
        timing: TypingTiming?,
    ) {
        if (effective != "npc") {
            stop(MinestomDialogueSpeechListener.StopReason.PRESENTATION_FALLBACK)
            resetProgress()
            return
        }
        if (
            timedSpeechListener != null &&
                !suppressed &&
                value.revealedGraphemes() > 0 &&
                (speechBegun != candidate || speechBeginRevision != value.renderRevision()) &&
                timing != null &&
                timing.sessionId() == value.sessionId() &&
                timing.nodeVisitId() == value.nodeVisitId() &&
                timing.renderRevision() == value.renderRevision() &&
                timing.remainingNanos(clock.nanoTime()) > 0
        ) {
            speechBegun = candidate
            speechBeginRevision = value.renderRevision()
            speechActive = true
            try {
                timedSpeechListener.onBegin(
                    MinestomDialogueSpeechBeginEvent(
                        value,
                        candidate.role,
                        candidate.speaker,
                        timing,
                    )
                )
            } catch (_: Throwable) {
                stop(MinestomDialogueSpeechListener.StopReason.LISTENER_FAILED)
                speechEnabled = false
                return
            }
        }
        if (speechIdentity != candidate) {
            speechIdentity = candidate
            speechRevealed = value.revealedGraphemes()
            speechGraphemes = Graphemes.split(value.text())
            return
        }
        val graphemes = speechGraphemes
        val current = value.revealedGraphemes().coerceIn(0, graphemes.size)
        val from = speechRevealed.coerceIn(0, current)
        speechRevealed = current
        if (current <= from || suppressed) return
        if (!speechActive) speechActive = true
        try {
            speechListener.onRevealed(
                MinestomDialogueSpeechEvent(
                    value,
                    candidate.role,
                    candidate.speaker,
                    graphemes.subList(from, current).joinToString(""),
                )
            )
        } catch (_: Throwable) {
            speechEnabled = false
            resetProgress()
            speechActive = false
            try {
                speechListener.onStop(MinestomDialogueSpeechListener.StopReason.LISTENER_FAILED)
            } catch (_: Throwable) {
                // Speech hooks are isolated from the dialogue runtime.
            }
        }
    }

    fun stop(
        reason: MinestomDialogueSpeechListener.StopReason,
        terminal: Boolean = false,
    ) {
        if (speechListener === MinestomDialogueSpeechListener.NO_OP) return
        if (terminal) {
            if (speechTerminalDelivered) return
            speechTerminalDelivered = true
        } else if (!speechActive) return
        speechActive = false
        if (!speechEnabled && !terminal) return
        try {
            speechListener.onStop(reason)
        } catch (_: Throwable) {
            speechEnabled = false
            if (!terminal) {
                try {
                    speechListener.onStop(MinestomDialogueSpeechListener.StopReason.LISTENER_FAILED)
                } catch (_: Throwable) {
                    // Speech hooks are isolated from the dialogue runtime.
                }
            }
        }
    }
}
