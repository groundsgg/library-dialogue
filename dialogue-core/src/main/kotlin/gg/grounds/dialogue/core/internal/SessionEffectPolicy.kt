package gg.grounds.dialogue.core.internal

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.definition.DialogueDefinition.Action
import gg.grounds.dialogue.core.definition.DialogueDefinition.Outcome
import gg.grounds.dialogue.core.port.ActionHandler.ActionRef
import gg.grounds.dialogue.core.port.ActionHandler.ActionRequest
import gg.grounds.dialogue.core.port.ActionHandler.ActionResult
import gg.grounds.dialogue.core.port.OutcomeSink.OutcomeEvent
import gg.grounds.dialogue.core.port.OutcomeSink.OutcomeResult
import gg.grounds.dialogue.core.validation.ContentFingerprint
import gg.grounds.dialogue.core.validation.ContentPin
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Immutable effect identity and result routing. The driver owns admission, pending references,
 * provider invocation, deadlines, cancellation and publication.
 */
internal object SessionEffectPolicy {
    data class Identity(
        val audienceId: String,
        val hostGeneration: Long,
        val sessionId: UUID,
        val nodeVisitId: Long,
        val contentPin: ContentPin,
    )

    data class ActionDecision(val target: String, val retainPending: Boolean)

    fun actionReference(action: Action, identity: Identity): ActionRef =
        ActionRef(
            UUID.nameUUIDFromBytes(
                "${identity.sessionId}:action:${identity.nodeVisitId}"
                    .toByteArray(StandardCharsets.UTF_8)
            ),
            payloadHash(action.key(), action.arguments(), identity),
            identity.audienceId,
            identity.hostGeneration,
            identity.sessionId,
            identity.nodeVisitId,
        )

    fun actionRequest(action: Action, reference: ActionRef, durable: Boolean): ActionRequest =
        ActionRequest(reference, action.key(), action.arguments(), durable)

    fun outcomeEvent(outcome: Outcome, identity: Identity): OutcomeEvent =
        OutcomeEvent(
            UUID.nameUUIDFromBytes(
                "${identity.sessionId}:outcome:${identity.nodeVisitId}"
                    .toByteArray(StandardCharsets.UTF_8)
            ),
            outcome.milestone,
            outcome.delivery,
            identity.audienceId,
            identity.hostGeneration,
            identity.sessionId,
            identity.nodeVisitId,
            payloadHash(outcome.milestone, emptyMap(), identity),
        )

    fun actionDecision(action: Action, value: ActionResult?, failed: Boolean): ActionDecision {
        val result = if (!failed && value != null) value else ActionResult.UNCERTAIN
        return ActionDecision(
            when (result) {
                ActionResult.SUCCESS -> action.onSuccess()
                ActionResult.REJECTED -> action.onRejected()
                ActionResult.UNAVAILABLE -> action.onUnavailable()
                ActionResult.UNCERTAIN -> action.onUncertain()
            },
            result == ActionResult.UNCERTAIN,
        )
    }

    fun outcomeTarget(outcome: Outcome, value: OutcomeResult?, failed: Boolean): String =
        when (val result = if (!failed && value != null) value else OutcomeResult.UNCERTAIN) {
            OutcomeResult.ACKNOWLEDGED -> outcome.onAcknowledged
            OutcomeResult.UNAVAILABLE -> outcome.onUnavailable
            OutcomeResult.UNCERTAIN -> outcome.onUncertain
        }

    private fun payloadHash(
        key: String,
        arguments: Map<String, ArgumentValue>,
        identity: Identity,
    ): String =
        ContentFingerprint.hash(
                ContentFingerprint.canonicalBytes(
                    mapOf(
                        "key" to key,
                        "arguments" to ContentFingerprint.argumentData(arguments),
                        "audience" to identity.audienceId,
                        "hostGeneration" to identity.hostGeneration,
                        "contentPin" to identity.contentPin.sha256,
                    )
                )
            )
            .sha256
}
