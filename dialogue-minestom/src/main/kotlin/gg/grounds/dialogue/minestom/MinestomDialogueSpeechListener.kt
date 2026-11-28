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
public interface MinestomDialogueSpeechListener {
    /**
     * Receives naturally revealed grapheme deltas from acknowledged NPC reveal frames on the player
     * instance scheduler. speakerRole is the authored logical key; view.speaker is display text.
     * Exceptions disable the optional hooks without failing the dialogue.
     */
    public fun onRevealed(event: MinestomDialogueSpeechEvent)

    /**
     * Stops optional speech effects on the player instance scheduler. Ordinary pauses may be
     * followed by terminal stop, so cleanup should be idempotent; the listener owns its own
     * effects.
     */
    public fun onStop(reason: StopReason)

    public enum class StopReason {
        PAUSED,
        CONTENT_REPLACED,
        PRESENTATION_FALLBACK,
        PRESENTATION_FAILED,
        SESSION_ENDED,
        SESSION_FAILED,
        DISCONNECTED,
        LISTENER_FAILED,
    }

    public companion object {
        @JvmField
        public val NO_OP: MinestomDialogueSpeechListener =
            object : MinestomDialogueSpeechListener {
                /**
                 * Receives naturally revealed grapheme deltas from acknowledged NPC reveal frames
                 * on the player instance scheduler. speakerRole is the authored logical key;
                 * view.speaker is display text. Exceptions disable the optional hooks without
                 * failing the dialogue.
                 */
                override fun onRevealed(event: MinestomDialogueSpeechEvent) = Unit

                /**
                 * Stops optional speech effects on the player instance scheduler. Ordinary pauses
                 * may be followed by terminal stop, so cleanup should be idempotent; the listener
                 * owns its own effects.
                 */
                override fun onStop(reason: StopReason) = Unit
            }
    }
}

/** A naturally revealed grapheme delta for one message and its resolved speaker. */
public class MinestomDialogueSpeechEvent(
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
public class MinestomDialogueSpeechBeginEvent(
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
public interface MinestomDialogueTimedSpeechListener : MinestomDialogueSpeechListener {
    /**
     * Receives the first positive acknowledged NPC reveal frame before its authoritative typing
     * deadline on the player instance scheduler. The borrowed speaker binding remains live; this
     * notification does not own the shared NPC or create another reveal clock.
     */
    public fun onBegin(event: MinestomDialogueSpeechBeginEvent)
}
