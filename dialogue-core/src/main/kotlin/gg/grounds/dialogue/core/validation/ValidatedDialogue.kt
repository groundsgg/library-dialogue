package gg.grounds.dialogue.core.validation

import gg.grounds.dialogue.core.definition.DialogueDefinition
import gg.grounds.dialogue.core.text.TextCatalog

/** Only the validator issues activation proof. */
public class ValidatedDialogue
private constructor(
    /** Definition snapshot that passed validation. */
    @get:JvmName("definition") public val definition: DialogueDefinition,
    /** Text catalogue that passed validation. */
    @get:JvmName("texts") public val texts: TextCatalog,
    /** Host catalogue used during validation. */
    @get:JvmName("catalog") public val catalog: HostCatalog,
    /** Limits used during validation. */
    @get:JvmName("limits") public val limits: ValidationLimits,
) {
    /** Cached fingerprint of the validated definition and text catalogue. */
    @get:JvmName("contentPin")
    public val contentPin: ContentPin = ContentFingerprint.pin(definition, texts)

    public companion object {
        @JvmSynthetic
        internal fun issue(
            definition: DialogueDefinition,
            texts: TextCatalog,
            host: HostCatalog,
            limits: ValidationLimits,
        ): ValidatedDialogue = ValidatedDialogue(definition, texts, host, limits)
    }
}
