package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.port.HostBindings
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.core.validation.ValidatedDialogue

@JvmSuppressWildcards
public class DialogueStart(
    /** Host-assigned nonblank request identity. */
    @get:JvmName("requestId") public val requestId: String,
    /** Host-assigned audience identity. */
    @get:JvmName("audienceId") public val audienceId: String,
    /** Nonnegative host connection generation. */
    @get:JvmName("hostGeneration") public val hostGeneration: Long,
    /** Validated content snapshot. */
    @get:JvmName("content") public val content: ValidatedDialogue,
    /** Host services for this start. */
    @get:JvmName("bindings") public val bindings: HostBindings,
    context: Map<String, ArgumentValue>,
    /** Initial locale context. */
    @get:JvmName("locale") public val locale: LocaleContext,
    /** Initial presentation preferences. */
    @get:JvmName("preferences") public val preferences: PresentationPreferences,
    /** Cancellation token supplied by the host. */
    @get:JvmName("cancellation") public val cancellation: CancellationToken,
    /** Nonnegative opening input sequence. */
    @get:JvmName("openingImpulse") public val openingImpulse: Long,
) {
    /** Unmodifiable snapshot of scalar session context. */
    @get:JvmName("context")
    public val context: Map<String, ArgumentValue> = java.util.Map.copyOf(context)

    init {
        require(requestId.isNotBlank() && hostGeneration >= 0 && openingImpulse >= 0) {
            "Invalid start identity"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is DialogueStart &&
            requestId == other.requestId &&
            audienceId == other.audienceId &&
            hostGeneration == other.hostGeneration &&
            content == other.content &&
            bindings == other.bindings &&
            context == other.context &&
            locale == other.locale &&
            preferences == other.preferences &&
            cancellation == other.cancellation &&
            openingImpulse == other.openingImpulse

    override fun hashCode(): Int {
        var hash = requestId.hashCode()
        hash = 31 * hash + audienceId.hashCode()
        hash = 31 * hash + hostGeneration.hashCode()
        hash = 31 * hash + content.hashCode()
        hash = 31 * hash + bindings.hashCode()
        hash = 31 * hash + context.hashCode()
        hash = 31 * hash + locale.hashCode()
        hash = 31 * hash + preferences.hashCode()
        hash = 31 * hash + cancellation.hashCode()
        hash = 31 * hash + openingImpulse.hashCode()
        return hash
    }

    override fun toString(): String =
        "DialogueStart[requestId=$requestId, audienceId=$audienceId, hostGeneration=$hostGeneration, content=$content, bindings=$bindings, context=$context, locale=$locale, preferences=$preferences, cancellation=$cancellation, openingImpulse=$openingImpulse]"
}
