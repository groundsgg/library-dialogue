package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.port.ActionHandler.ActionRef
import gg.grounds.dialogue.core.validation.ContentPin
import java.util.UUID

public class DialogueView(
    /** Identity of the owning session. */
    @get:JvmName("sessionId") public val sessionId: UUID,
    /** Identity of the validated content snapshot. */
    @get:JvmName("contentPin") public val contentPin: ContentPin,
    /** Current author-defined node identity. */
    @get:JvmName("nodeId") public val nodeId: String,
    /** Identity of this visit to the node. */
    @get:JvmName("nodeVisitId") public val nodeVisitId: Long,
    /** State captured by this view. */
    @get:JvmName("state") public val state: State,
    /** Captured semantic state revision. */
    @get:JvmName("stateRevision") public val stateRevision: Long,
    /** Captured render revision. */
    @get:JvmName("renderRevision") public val renderRevision: Long,
    /** Locale tag used by this view. */
    @get:JvmName("localeTag") public val localeTag: String,
    /** Resolved speaker display text; may be empty. */
    @get:JvmName("speaker") public val speaker: String,
    /** Full resolved text; revealedGraphemes controls the visible prefix. */
    @get:JvmName("text") public val text: String,
    choices: List<ChoiceView>,
    /** Selected choice identity, or null when none is selected. */
    @get:JvmName("selectedChoiceId") public val selectedChoiceId: String?,
    /** Total text length in grapheme clusters. */
    @get:JvmName("totalGraphemes") public val totalGraphemes: Int,
    /** Revealed text length in grapheme clusters. */
    @get:JvmName("revealedGraphemes") public val revealedGraphemes: Int,
    /** Input hint phase captured by this view. */
    @get:JvmName("hint") public val hint: HintPhase,
    /** Machine-readable notice code; empty when absent. */
    @get:JvmName("notice") public val notice: String,
    /** Pending action reference, or null when none is pending. */
    @get:JvmName("pendingAction") public val pendingAction: ActionRef?,
) {
    /** Unmodifiable snapshot of the supplied choices. */
    @get:JvmName("choices") public val choices: List<ChoiceView> = java.util.List.copyOf(choices)

    override fun equals(other: Any?): Boolean =
        other is DialogueView &&
            sessionId == other.sessionId &&
            contentPin == other.contentPin &&
            nodeId == other.nodeId &&
            nodeVisitId == other.nodeVisitId &&
            state == other.state &&
            stateRevision == other.stateRevision &&
            renderRevision == other.renderRevision &&
            localeTag == other.localeTag &&
            speaker == other.speaker &&
            text == other.text &&
            choices == other.choices &&
            selectedChoiceId == other.selectedChoiceId &&
            totalGraphemes == other.totalGraphemes &&
            revealedGraphemes == other.revealedGraphemes &&
            hint == other.hint &&
            notice == other.notice &&
            pendingAction == other.pendingAction

    override fun hashCode(): Int {
        var hash = (sessionId?.hashCode() ?: 0)
        hash = 31 * hash + (contentPin?.hashCode() ?: 0)
        hash = 31 * hash + (nodeId?.hashCode() ?: 0)
        hash = 31 * hash + nodeVisitId.hashCode()
        hash = 31 * hash + (state?.hashCode() ?: 0)
        hash = 31 * hash + stateRevision.hashCode()
        hash = 31 * hash + renderRevision.hashCode()
        hash = 31 * hash + (localeTag?.hashCode() ?: 0)
        hash = 31 * hash + (speaker?.hashCode() ?: 0)
        hash = 31 * hash + (text?.hashCode() ?: 0)
        hash = 31 * hash + choices.hashCode()
        hash = 31 * hash + (selectedChoiceId?.hashCode() ?: 0)
        hash = 31 * hash + totalGraphemes.hashCode()
        hash = 31 * hash + revealedGraphemes.hashCode()
        hash = 31 * hash + (hint?.hashCode() ?: 0)
        hash = 31 * hash + (notice?.hashCode() ?: 0)
        hash = 31 * hash + (pendingAction?.hashCode() ?: 0)
        return hash
    }

    override fun toString(): String =
        "DialogueView[sessionId=$sessionId, contentPin=$contentPin, nodeId=$nodeId, nodeVisitId=$nodeVisitId, state=$state, stateRevision=$stateRevision, renderRevision=$renderRevision, localeTag=$localeTag, speaker=$speaker, text=$text, choices=$choices, selectedChoiceId=$selectedChoiceId, totalGraphemes=$totalGraphemes, revealedGraphemes=$revealedGraphemes, hint=$hint, notice=$notice, pendingAction=$pendingAction]"

    public enum class State {
        PREPARING,
        REVEALING,
        WAITING_FOR_INPUT,
        WAITING_FOR_PROVIDER,
        CLOSING,
        CLOSED,
    }

    public enum class HintPhase {
        REVEAL,
        CHOOSE,
        CONTINUE,
        FINISH,
        BUSY,
    }

    public enum class Availability {
        AVAILABLE,
        UNAVAILABLE,
    }

    @JvmRecord
    public data class ChoiceView(
        val id: String,
        val label: String,
        val availability: Availability,
        val unavailableReason: String?,
    )
}
