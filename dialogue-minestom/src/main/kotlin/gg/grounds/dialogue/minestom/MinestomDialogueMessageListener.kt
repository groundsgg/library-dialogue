package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueView

/**
 * Optional message-scoped effects, independent of the typewriter duration.
 *
 * Registered through the existing speechListener request argument. Callbacks run on the player
 * instance scheduler after a successful current NPC presentation. Natural reveal completion does
 * not interrupt the message. Legacy speech callbacks retain their existing semantics.
 */
public interface MinestomDialogueMessageListener : MinestomDialogueSpeechListener {
    /** Starts effects once for one acknowledged message visit, including instant text. */
    public fun onMessagePresented(event: MinestomDialogueMessageEvent)

    /** Stops effects for this exact visit; late notifications must not affect another visit. */
    public fun onMessageInterrupted(event: MinestomDialogueMessageInterruption)
}

/** One successfully displayed, content-pinned NPC message and its borrowed speaker binding. */
public class MinestomDialogueMessageEvent(
    /** Semantic view identifying the session, visit and content pin. */
    @get:JvmName("view") public val view: DialogueView,
    /** Authored speaker role rather than its localized display name. */
    @get:JvmName("speakerRole") public val speakerRole: String,
    /** Borrowed speaker binding, never transferred to the listener. */
    @get:JvmName("speaker") public val speaker: MinestomSpeakerBinding,
)

/** Interruption of the previously acknowledged message, rather than a typewriter pause. */
public class MinestomDialogueMessageInterruption(
    /** The exact message whose optional effects are being interrupted. */
    @get:JvmName("message") public val message: MinestomDialogueMessageEvent,
    /** Cause; manual reveal is emitted only for accepted current input. */
    @get:JvmName("reason") public val reason: Reason,
) {
    /** Message lifecycle interruption causes, independent of ordinary reveal completion. */
    public enum class Reason {
        MANUAL_REVEAL,
        PAUSED,
        CONTENT_REPLACED,
        PRESENTATION_FALLBACK,
        PRESENTATION_FAILED,
        SESSION_ENDED,
        SESSION_FAILED,
        DISCONNECTED,
        LISTENER_FAILED,
    }
}
