package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.definition.ArgumentValue
import java.util.UUID
import java.util.concurrent.CompletionStage

public fun interface ConditionProvider {
    @JvmSuppressWildcards
    public class ConditionRequest(
        /** Host condition ID, or null when absent. */
        @get:JvmName("key") public val key: String?,
        arguments: Map<String, ArgumentValue>,
        /** Host-supplied audience identity, or null when absent. */
        @get:JvmName("audienceId") public val audienceId: String?,
        /** Host-supplied connection generation. */
        @get:JvmName("hostGeneration") public val hostGeneration: Long,
        /** Session identity, or null when absent. */
        @get:JvmName("sessionId") public val sessionId: UUID?,
        /** Identity of the node visit. */
        @get:JvmName("nodeVisitId") public val nodeVisitId: Long,
    ) {
        /** Unmodifiable snapshot of the supplied arguments. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentValue> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is ConditionRequest &&
                key == other.key &&
                arguments == other.arguments &&
                audienceId == other.audienceId &&
                hostGeneration == other.hostGeneration &&
                sessionId == other.sessionId &&
                nodeVisitId == other.nodeVisitId

        override fun hashCode(): Int {
            var hash = (key?.hashCode() ?: 0)
            hash = 31 * hash + arguments.hashCode()
            hash = 31 * hash + (audienceId?.hashCode() ?: 0)
            hash = 31 * hash + hostGeneration.hashCode()
            hash = 31 * hash + (sessionId?.hashCode() ?: 0)
            hash = 31 * hash + nodeVisitId.hashCode()
            return hash
        }

        override fun toString(): String =
            "ConditionRequest[key=$key, arguments=$arguments, audienceId=$audienceId, hostGeneration=$hostGeneration, sessionId=$sessionId, nodeVisitId=$nodeVisitId]"
    }

    public enum class ConditionResult {
        TRUE,
        FALSE,
        UNAVAILABLE,
    }

    /**
     * Evaluates the supplied node-visit request. UNAVAILABLE is distinct from FALSE, including when
     * a condition is negated. Core bounds waiting and fences late results; a timeout or cancelled
     * observation does not cancel an external computation. Providers must not apply dialogue
     * actions.
     */
    public fun evaluate(request: ConditionRequest): CompletionStage<ConditionResult>
}
