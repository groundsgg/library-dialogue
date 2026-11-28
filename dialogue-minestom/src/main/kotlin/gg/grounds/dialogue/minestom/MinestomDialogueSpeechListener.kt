package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.runtime.TypingTiming

/**
 * Optional application hooks for speaker-specific presentation effects.
 *
 * Both callbacks run on the player's instance scheduler. [onRevealed] reports only grapheme deltas
 * from successfully presented NPC-surface REVEALING frames; skipped text and the final
 * WAITING_FOR_INPUT frame are excluded. [MinestomDialogueSpeechEvent.speakerRole] is the dialogue
 * graph role key, not its localized display label. An ordinary stop may be followed by a terminal
 * stop, so cleanup should be idempotent. Exceptions disable these optional hooks without failing
 * the dialogue.
 */
interface MinestomDialogueSpeechListener {
    fun onRevealed(event: MinestomDialogueSpeechEvent)

    fun onStop(reason: StopReason)

    enum class StopReason {
        PAUSED,
        CONTENT_REPLACED,
        PRESENTATION_FALLBACK,
        PRESENTATION_FAILED,
        SESSION_ENDED,
        SESSION_FAILED,
        DISCONNECTED,
        LISTENER_FAILED,
    }

    companion object {
        @JvmField
        val NO_OP: MinestomDialogueSpeechListener =
            object : MinestomDialogueSpeechListener {
                override fun onRevealed(event: MinestomDialogueSpeechEvent) = Unit

                override fun onStop(reason: StopReason) = Unit
            }
    }
}

/** A naturally revealed grapheme delta for one message and its resolved speaker. */
class MinestomDialogueSpeechEvent(
    /** Semantic view associated with this speech event. */
    @get:JvmName("view") public val view: DialogueView,
    /** Logical speaker identifier from the active authored message. */
    @get:JvmName("speakerRole") public val speakerRole: String,
    /** Borrowed binding for the resolved speaker; its anchor supplier remains live. */
    @get:JvmName("speaker") public val speaker: MinestomSpeakerBinding,
    /** Naturally revealed grapheme delta for this event. */
    @get:JvmName("revealed") public val revealed: String,
) {}

/** The first positive NPC frame presented before the authoritative typing deadline. */
class MinestomDialogueSpeechBeginEvent(
    /** Semantic view associated with this speech event. */
    @get:JvmName("view") public val view: DialogueView,
    /** Logical speaker identifier from the active authored message. */
    @get:JvmName("speakerRole") public val speakerRole: String,
    /** Borrowed binding for the resolved speaker; its anchor supplier remains live. */
    @get:JvmName("speaker") public val speaker: MinestomSpeakerBinding,
    /** Authoritative typing timing associated with this begin event. */
    @get:JvmName("timing") public val timing: TypingTiming,
) {}

/** Opt-in hooks for authoritative typing phase deadlines, preserving legacy listener behavior. */
interface MinestomDialogueTimedSpeechListener : MinestomDialogueSpeechListener {
    fun onBegin(event: MinestomDialogueSpeechBeginEvent)
}
