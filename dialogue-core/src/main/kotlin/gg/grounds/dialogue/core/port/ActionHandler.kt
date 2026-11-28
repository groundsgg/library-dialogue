package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.definition.ArgumentValue
import java.util.UUID
import java.util.concurrent.CompletionStage

/** Durable handlers register and deduplicate before dispatch. */
interface ActionHandler {
    @JvmRecord
    data class ActionRef(
        val requestId: UUID,
        val payloadHash: String?,
        val audienceId: String?,
        val hostGeneration: Long,
        val sessionId: UUID?,
        val nodeVisitId: Long,
    )

    @JvmSuppressWildcards
    class ActionRequest(
        /** Action identity and payload reference, or null when absent. */
        @get:JvmName("reference") public val reference: ActionRef?,
        /** Host action ID, or null when absent. */
        @get:JvmName("key") public val key: String?,
        arguments: Map<String, ArgumentValue>,
        /** Whether this action request requires durable handling. */
        @get:JvmName("durable") public val durable: Boolean,
    ) {
        /** Unmodifiable snapshot of the supplied arguments. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentValue> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is ActionRequest &&
                reference == other.reference &&
                key == other.key &&
                arguments == other.arguments &&
                durable == other.durable

        override fun hashCode(): Int {
            var hash = (reference?.hashCode() ?: 0)
            hash = 31 * hash + (key?.hashCode() ?: 0)
            hash = 31 * hash + arguments.hashCode()
            hash = 31 * hash + durable.hashCode()
            return hash
        }

        override fun toString(): String =
            "ActionRequest[reference=$reference, key=$key, arguments=$arguments, durable=$durable]"
    }

    enum class ActionResult {
        SUCCESS,
        REJECTED,
        UNAVAILABLE,
        UNCERTAIN,
    }

    enum class ActionStatus {
        PENDING,
        SUCCEEDED,
        REJECTED,
        UNAVAILABLE,
    }

    fun execute(request: ActionRequest): CompletionStage<ActionResult>

    fun reconcile(reference: ActionRef): CompletionStage<ActionStatus>
}
