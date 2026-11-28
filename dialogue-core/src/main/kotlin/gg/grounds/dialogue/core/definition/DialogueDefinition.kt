package gg.grounds.dialogue.core.definition

import java.util.Collections

/** Immutable author model shared by builders and the JSON codec. */
@JvmSuppressWildcards
public class DialogueDefinition(
    /** Author-defined dialogue identity. */
    @get:JvmName("id") public val id: String,
    /** Author-defined content version. */
    @get:JvmName("contentVersion") public val contentVersion: String,
    /** Identifier of the entry node. */
    @get:JvmName("entry") public val entry: String,
    /** Declared locale policy. */
    @get:JvmName("locales") public val locales: LocaleSpec,
    /** Required and optional host capabilities. */
    @get:JvmName("capabilities") public val capabilities: Capabilities,
    /** Declared interaction policy. */
    @get:JvmName("interaction") public val interaction: Interaction,
    /** Declared presentation policy. */
    @get:JvmName("presentation") public val presentation: Presentation,
    nodes: Map<String, Node>,
) {
    /** Unmodifiable insertion-ordered snapshot of the supplied nodes. */
    @get:JvmName("nodes")
    public val nodes: Map<String, Node> = Collections.unmodifiableMap(LinkedHashMap(nodes))

    override fun equals(other: Any?): Boolean =
        other is DialogueDefinition &&
            id == other.id &&
            contentVersion == other.contentVersion &&
            entry == other.entry &&
            locales == other.locales &&
            capabilities == other.capabilities &&
            interaction == other.interaction &&
            presentation == other.presentation &&
            nodes == other.nodes

    override fun hashCode(): Int {
        var hash = id.hashCode()
        hash = 31 * hash + contentVersion.hashCode()
        hash = 31 * hash + entry.hashCode()
        hash = 31 * hash + locales.hashCode()
        hash = 31 * hash + capabilities.hashCode()
        hash = 31 * hash + interaction.hashCode()
        hash = 31 * hash + presentation.hashCode()
        hash = 31 * hash + nodes.hashCode()
        return hash
    }

    override fun toString(): String =
        "DialogueDefinition[id=$id, contentVersion=$contentVersion, entry=$entry, locales=$locales, capabilities=$capabilities, interaction=$interaction, presentation=$presentation, nodes=$nodes]"

    public class LocaleSpec(
        /** Declared default locale tag. */
        @get:JvmName("defaultTag") public val defaultTag: String,
        supported: List<String>,
    ) {
        /** Unmodifiable snapshot of supported locale tags. */
        @get:JvmName("supported")
        public val supported: List<String> = java.util.List.copyOf(supported)

        override fun equals(other: Any?): Boolean =
            other is LocaleSpec && defaultTag == other.defaultTag && supported == other.supported

        override fun hashCode(): Int {
            var hash = defaultTag.hashCode()
            hash = 31 * hash + supported.hashCode()
            return hash
        }

        override fun toString(): String = "LocaleSpec[defaultTag=$defaultTag, supported=$supported]"
    }

    public class Capabilities(
        required: Set<String>,
        optional: Set<String>,
    ) {
        /** Unmodifiable snapshot of required capability keys. */
        @get:JvmName("required") public val required: Set<String> = java.util.Set.copyOf(required)
        /** Unmodifiable snapshot of optional capability keys. */
        @get:JvmName("optional") public val optional: Set<String> = java.util.Set.copyOf(optional)

        override fun equals(other: Any?): Boolean =
            other is Capabilities && required == other.required && optional == other.optional

        override fun hashCode(): Int {
            var hash = required.hashCode()
            hash = 31 * hash + optional.hashCode()
            return hash
        }

        override fun toString(): String = "Capabilities[required=$required, optional=$optional]"
    }

    @JvmRecord
    public data class LookAway(
        val enabled: Boolean,
        val exitAngleDegrees: Double,
        val exitDelayMs: Long,
        val resetAngleDegrees: Double,
    )

    @JvmRecord public data class Interaction(val lookAway: LookAway, val maxDistanceBlocks: Double)

    public class Presentation(
        /** Declared focus mode. */
        @get:JvmName("focus") public val focus: String,
        /** Declared near-framing mode. */
        @get:JvmName("nearFraming") public val nearFraming: String,
        /** Declared vignette mode. */
        @get:JvmName("vignette") public val vignette: String,
        hideHud: Set<String>,
    ) {
        /** Unmodifiable snapshot of hidden HUD element keys. */
        @get:JvmName("hideHud") public val hideHud: Set<String> = java.util.Set.copyOf(hideHud)

        override fun equals(other: Any?): Boolean =
            other is Presentation &&
                focus == other.focus &&
                nearFraming == other.nearFraming &&
                vignette == other.vignette &&
                hideHud == other.hideHud

        override fun hashCode(): Int {
            var hash = focus.hashCode()
            hash = 31 * hash + nearFraming.hashCode()
            hash = 31 * hash + vignette.hashCode()
            hash = 31 * hash + hideHud.hashCode()
            return hash
        }

        override fun toString(): String =
            "Presentation[focus=$focus, nearFraming=$nearFraming, vignette=$vignette, hideHud=$hideHud]"
    }

    public sealed interface Node

    public class Message(
        /** Logical speaker ID from the host catalogue. */
        @get:JvmName("speaker") public val speaker: String,
        /** Catalogue key for the message text. */
        @get:JvmName("text") public val text: String,
        /** Optional gesture key; null means no gesture. */
        @get:JvmName("gesture") public val gesture: String?,
        choices: List<Choice>,
        /** Next node for a non-choice message; null for a choice message. */
        @get:JvmName("next") public val next: String?,
    ) : Node {
        /** Unmodifiable snapshot of the supplied choices. */
        @get:JvmName("choices") public val choices: List<Choice> = java.util.List.copyOf(choices)

        init {
            require(choices.isEmpty() != (next == null)) { "MESSAGE_CONTINUATION" }
        }

        override fun equals(other: Any?): Boolean =
            other is Message &&
                speaker == other.speaker &&
                text == other.text &&
                gesture == other.gesture &&
                choices == other.choices &&
                next == other.next

        override fun hashCode(): Int {
            var hash = speaker.hashCode()
            hash = 31 * hash + text.hashCode()
            hash = 31 * hash + (gesture?.hashCode() ?: 0)
            hash = 31 * hash + choices.hashCode()
            hash = 31 * hash + (next?.hashCode() ?: 0)
            return hash
        }

        override fun toString(): String =
            "Message[speaker=$speaker, text=$text, gesture=$gesture, choices=$choices, next=$next]"
    }

    @JvmRecord
    public data class Choice(
        val id: String,
        val text: String,
        val to: String,
        val defaultChoice: Boolean,
        val condition: Condition?,
    )

    @JvmSuppressWildcards
    public class Condition(
        /** Host handler key. */
        @get:JvmName("key") public val key: String,
        arguments: Map<String, ArgumentValue>,
        /** Whether the condition result is negated. */
        @get:JvmName("negated") public val negated: Boolean,
    ) {
        /** Unmodifiable snapshot of scalar handler arguments. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentValue> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is Condition &&
                key == other.key &&
                arguments == other.arguments &&
                negated == other.negated

        override fun hashCode(): Int {
            var hash = key.hashCode()
            hash = 31 * hash + arguments.hashCode()
            hash = 31 * hash + negated.hashCode()
            return hash
        }

        override fun toString(): String =
            "Condition[key=$key, arguments=$arguments, negated=$negated]"
    }

    @JvmRecord public data class Case(val condition: Condition, val to: String)

    public class Branch(
        cases: List<Case>,
        /** Destination when no branch case matches. */
        @get:JvmName("defaultTo") public val defaultTo: String,
        /** Destination when a condition is unavailable. */
        @get:JvmName("unavailableTo") public val unavailableTo: String,
    ) : Node {
        /** Unmodifiable snapshot of ordered branch cases. */
        @get:JvmName("cases") public val cases: List<Case> = java.util.List.copyOf(cases)

        override fun equals(other: Any?): Boolean =
            other is Branch &&
                cases == other.cases &&
                defaultTo == other.defaultTo &&
                unavailableTo == other.unavailableTo

        override fun hashCode(): Int {
            var hash = cases.hashCode()
            hash = 31 * hash + defaultTo.hashCode()
            hash = 31 * hash + unavailableTo.hashCode()
            return hash
        }

        override fun toString(): String =
            "Branch[cases=$cases, defaultTo=$defaultTo, unavailableTo=$unavailableTo]"
    }

    @JvmSuppressWildcards
    public class Action(
        /** Host handler key. */
        @get:JvmName("key") public val key: String,
        arguments: Map<String, ArgumentValue>,
        /** Destination after action success. */
        @get:JvmName("onSuccess") public val onSuccess: String,
        /** Destination after action rejection. */
        @get:JvmName("onRejected") public val onRejected: String,
        /** Destination when the action is unavailable. */
        @get:JvmName("onUnavailable") public val onUnavailable: String,
        /** Destination when the action result is uncertain. */
        @get:JvmName("onUncertain") public val onUncertain: String,
    ) : Node {
        /** Unmodifiable snapshot of scalar handler arguments. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentValue> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is Action &&
                key == other.key &&
                arguments == other.arguments &&
                onSuccess == other.onSuccess &&
                onRejected == other.onRejected &&
                onUnavailable == other.onUnavailable &&
                onUncertain == other.onUncertain

        override fun hashCode(): Int {
            var hash = key.hashCode()
            hash = 31 * hash + arguments.hashCode()
            hash = 31 * hash + onSuccess.hashCode()
            hash = 31 * hash + onRejected.hashCode()
            hash = 31 * hash + onUnavailable.hashCode()
            hash = 31 * hash + onUncertain.hashCode()
            return hash
        }

        override fun toString(): String =
            "Action[key=$key, arguments=$arguments, onSuccess=$onSuccess, onRejected=$onRejected, onUnavailable=$onUnavailable, onUncertain=$onUncertain]"
    }

    public enum class Delivery {
        LOCAL,
        DURABLE,
    }

    @JvmRecord
    public data class Outcome(
        val milestone: String,
        val delivery: Delivery,
        val onAcknowledged: String,
        val onUnavailable: String,
        val onUncertain: String,
    ) : Node

    @JvmRecord public data class End(val reason: String) : Node
}
