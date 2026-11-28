package gg.grounds.dialogue.json

import gg.grounds.dialogue.core.definition.DialogueDefinition
import gg.grounds.dialogue.core.text.TextCatalog
import gg.grounds.dialogue.core.validation.ContentFingerprint
import gg.grounds.dialogue.core.validation.ContentPin

public class ContentCanonicalizer {
    /**
     * Returns the common versioned definition/text content fingerprint without validating or
     * activating content. No serializer-specific classes are exposed to callers.
     */
    public fun pin(definition: DialogueDefinition, texts: TextCatalog): ContentPin =
        ContentFingerprint.pin(definition, texts)
}
