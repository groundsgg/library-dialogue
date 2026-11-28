package gg.grounds.dialogue.core.validation

import gg.grounds.dialogue.core.validation.ValidationReport.Problem
import gg.grounds.dialogue.core.validation.ValidationReport.Severity

public class HostCatalog(
    /** Host-supplied catalogue generation identity. */
    @get:JvmName("generation") public val generation: String,
    speakers: Set<String>,
    conditions: Map<String, ProviderSpec>,
    actions: Map<String, ProviderSpec>,
    gestures: Set<String>,
    capabilities: Set<String>,
    /** Whether the host declares durable outcome support. */
    @get:JvmName("durableOutcomes") public val durableOutcomes: Boolean,
) {
    /** Unmodifiable snapshot of declared host speaker IDs. */
    @get:JvmName("speakers") public val speakers: Set<String> = java.util.Set.copyOf(speakers)
    /** Unmodifiable snapshot indexed by host condition IDs. */
    @get:JvmName("conditions")
    public val conditions: Map<String, ProviderSpec> = java.util.Map.copyOf(conditions)
    /** Unmodifiable snapshot indexed by host action IDs. */
    @get:JvmName("actions")
    public val actions: Map<String, ProviderSpec> = java.util.Map.copyOf(actions)
    /** Unmodifiable snapshot of declared host gesture IDs. */
    @get:JvmName("gestures") public val gestures: Set<String> = java.util.Set.copyOf(gestures)
    /** Unmodifiable snapshot of host capability IDs. */
    @get:JvmName("capabilities")
    public val capabilities: Set<String> = java.util.Set.copyOf(capabilities)

    override fun equals(other: Any?): Boolean =
        other is HostCatalog &&
            generation == other.generation &&
            speakers == other.speakers &&
            conditions == other.conditions &&
            actions == other.actions &&
            gestures == other.gestures &&
            capabilities == other.capabilities &&
            durableOutcomes == other.durableOutcomes

    override fun hashCode(): Int {
        var hash = generation.hashCode()
        hash = 31 * hash + speakers.hashCode()
        hash = 31 * hash + conditions.hashCode()
        hash = 31 * hash + actions.hashCode()
        hash = 31 * hash + gestures.hashCode()
        hash = 31 * hash + capabilities.hashCode()
        hash = 31 * hash + durableOutcomes.hashCode()
        return hash
    }

    override fun toString(): String =
        "HostCatalog[generation=$generation, speakers=$speakers, conditions=$conditions, actions=$actions, gestures=$gestures, capabilities=$capabilities, durableOutcomes=$durableOutcomes]"

    /** Shared validation includes declarations that no current dialogue references. */
    public fun structuralProblems(limits: ValidationLimits): List<Problem> {
        val problems = ArrayList<Problem>()
        fun report(code: String, path: String, message: String) {
            problems.add(
                Problem(code, Severity.ERROR, "context/host-catalog.json", path, null, message)
            )
        }
        fun id(value: String, path: String) {
            if (
                value.isBlank() ||
                    value.codePointCount(0, value.length) > limits.idCodepoints ||
                    !IDENTIFIER.matches(value)
            ) {
                report("ID_INVALID", path, "Invalid declaration identifier")
            }
        }
        if (
            generation.isBlank() ||
                generation.codePointCount(0, generation.length) > limits.idCodepoints ||
                !DialogueValidator.validUnicode(generation)
        ) {
            report("HOST_GENERATION_INVALID", "/generation", "Invalid host generation")
        }
        speakers.forEach { id(it, "/speakers") }
        gestures.forEach { id(it, "/gestures") }
        capabilities.forEach { id(it, "/capabilities") }
        java.util.Map.of("conditions", conditions, "actions", actions).forEach { (group, providers)
            ->
            providers.forEach { (key, spec) ->
                id(key, "/$group")
                spec.arguments.keys.forEach { id(it, "/$group/$key/arguments") }
            }
        }
        return java.util.List.copyOf(problems)
    }

    public enum class Kind {
        TEXT,
        NUMBER,
        BOOLEAN,
        NULL,
    }

    @JvmRecord
    public data class ArgumentSpec(val kind: Kind, val required: Boolean, val nullable: Boolean)

    public class ProviderSpec(
        arguments: Map<String, ArgumentSpec>,
        /** Whether the provider declares durable handling support. */
        @get:JvmName("durable") public val durable: Boolean,
    ) {
        /** Unmodifiable snapshot of argument declarations indexed by argument IDs. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentSpec> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is ProviderSpec && arguments == other.arguments && durable == other.durable

        override fun hashCode(): Int {
            var hash = arguments.hashCode()
            hash = 31 * hash + durable.hashCode()
            return hash
        }

        override fun toString(): String = "ProviderSpec[arguments=$arguments, durable=$durable]"
    }

    private companion object {
        val IDENTIFIER = Regex("[a-zA-Z0-9_.:/-]+")
    }
}
