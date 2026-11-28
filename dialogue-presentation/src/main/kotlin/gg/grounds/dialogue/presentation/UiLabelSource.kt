package gg.grounds.dialogue.presentation

import gg.grounds.dialogue.core.runtime.DialogueView
import java.util.Locale

/** Synchronous projection from already loaded host translations; all output is plain text. */
fun interface UiLabelSource {
    class LabelRequest
    @JvmOverloads
    constructor(
        /** Host-supplied locale tag used for label selection. */
        @get:JvmName("localeTag") public val localeTag: String,
        /** Semantic hint phase for this label request. */
        @get:JvmName("phase") public val phase: DialogueView.HintPhase,
        /** Control presentation metadata for this request. */
        @get:JvmName("controls") public val controls: DialoguePresenter.Controls,
        /** Semantic notice code supplied for label resolution. */
        @get:JvmName("notice") public val notice: String,
        unavailableReasons: Map<String, String>,
        /** Whether the label source is asked to use control glyphs. */
        @get:JvmName("controlIcons") public val controlIcons: Boolean = false,
    ) {
        /** Unmodifiable snapshot of unavailable-choice reason codes indexed by choice ID. */
        @get:JvmName("unavailableReasons")
        public val unavailableReasons: Map<String, String> =
            java.util.Map.copyOf(unavailableReasons)

        override fun equals(other: Any?): Boolean =
            other is LabelRequest &&
                localeTag == other.localeTag &&
                phase == other.phase &&
                controls == other.controls &&
                notice == other.notice &&
                unavailableReasons == other.unavailableReasons &&
                controlIcons == other.controlIcons

        override fun hashCode(): Int =
            ((((localeTag.hashCode() * 31 + phase.hashCode()) * 31 + controls.hashCode()) * 31 +
                notice.hashCode()) * 31 + unavailableReasons.hashCode()) * 31 +
                controlIcons.hashCode()

        override fun toString(): String =
            "LabelRequest[localeTag=$localeTag, phase=$phase, controls=$controls, notice=$notice, unavailableReasons=$unavailableReasons, controlIcons=$controlIcons]"
    }

    class UiLabels(hint: String, notice: String, choiceReasons: Map<String, String>) {
        /** Resolved plain-text control hint. */
        @get:JvmName("hint") public val hint: String = hint
        /** Resolved plain-text notice. */
        @get:JvmName("notice") public val notice: String = notice
        /** Unmodifiable snapshot of resolved plain-text reasons indexed by choice ID. */
        @get:JvmName("choiceReasons")
        public val choiceReasons: Map<String, String> = java.util.Map.copyOf(choiceReasons)

        override fun equals(other: Any?): Boolean =
            other is UiLabels &&
                hint == other.hint &&
                notice == other.notice &&
                choiceReasons == other.choiceReasons

        override fun hashCode(): Int =
            (hint.hashCode() * 31 + notice.hashCode()) * 31 + choiceReasons.hashCode()

        override fun toString(): String =
            "UiLabels[hint=$hint, notice=$notice, choiceReasons=$choiceReasons]"
    }

    fun resolve(request: LabelRequest): UiLabels

    companion object {
        @JvmStatic
        fun defaults(): UiLabelSource = UiLabelSource { request ->
            val de = Locale.forLanguageTag(request.localeTag).language == "de"
            val action =
                if (request.controlIcons)
                    when (request.controls.confirm) {
                        DialoguePresenter.ConfirmAction.ATTACK -> ControlGlyphs.ATTACK
                        DialoguePresenter.ConfirmAction.USE -> ControlGlyphs.USE
                        DialoguePresenter.ConfirmAction.SWAP_HANDS -> ControlGlyphs.SWAP_HANDS
                    }
                else
                    when (request.controls.confirm) {
                        DialoguePresenter.ConfirmAction.ATTACK -> if (de) "Angreifen" else "Attack"
                        DialoguePresenter.ConfirmAction.USE -> if (de) "Benutzen" else "Use"
                        DialoguePresenter.ConfirmAction.SWAP_HANDS ->
                            if (de) "Offhandwechsel" else "Swap hands"
                    }
            val verb =
                when (request.phase) {
                    DialogueView.HintPhase.REVEAL -> if (de) "Text anzeigen" else "Reveal text"
                    DialogueView.HintPhase.CHOOSE -> if (de) "Auswählen" else "Select"
                    DialogueView.HintPhase.CONTINUE -> if (de) "Weiter" else "Continue"
                    DialogueView.HintPhase.FINISH -> if (de) "Beenden" else "End"
                    DialogueView.HintPhase.BUSY -> if (de) "Bitte warten" else "Please wait"
                }
            val prefix =
                if (request.controls.scroll && request.phase == DialogueView.HintPhase.CHOOSE) {
                    if (request.controlIcons) "${ControlGlyphs.SCROLL} · "
                    else if (de) "Scrollen · " else "Scroll · "
                } else ""
            val unavailable = if (de) "Nicht verfügbar" else "Unavailable"
            val notice =
                when (request.notice) {
                    "CHOICES_CHANGED" -> if (de) "Antworten geändert" else "Choices changed"
                    "CHOICE_UNAVAILABLE" -> unavailable
                    else -> ""
                }
            UiLabels(
                "$prefix$action · $verb",
                notice,
                request.unavailableReasons.keys.associateWith { unavailable },
            )
        }
    }
}
