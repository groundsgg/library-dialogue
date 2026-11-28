package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.definition.ArgumentValue
import java.util.UUID
import java.util.concurrent.CompletionStage

/** Durable handlers register and deduplicate before dispatch. */
public interface ActionHandler {
    @JvmRecord
    public data class ActionRef(
        val requestId: UUID,
        val payloadHash: String?,
        val audienceId: String?,
        val hostGeneration: Long,
        val sessionId: UUID?,
        val nodeVisitId: Long,
    )

    @JvmSuppressWildcards
    public class ActionRequest(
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

    public enum class ActionResult {
        SUCCESS,
        REJECTED,
        UNAVAILABLE,
        UNCERTAIN,
    }

    public enum class ActionStatus {
        PENDING,
        SUCCEEDED,
        REJECTED,
        UNAVAILABLE,
    }

    /**
     * Dispatches this action once for its supplied reference. Durable handlers must register and
     * deduplicate before dispatch. SUCCESS, REJECTED and UNAVAILABLE select their authored paths;
     * UNCERTAIN, timeout or failure cannot certify that an external side effect did not occur. Core
     * retains uncertain durable references for reconciliation and fences late session results.
     */
    public fun execute(request: ActionRequest): CompletionStage<ActionResult>

    /**
     * Queries durable state for the exact action reference without redispatching the action.
     * PENDING does not establish success or release. This host operation does not restore a closed
     * dialogue; the host owns durable storage, retries and reconciliation beyond session
     * completion.
     */
    public fun reconcile(reference: ActionRef): CompletionStage<ActionStatus>
}
