package gg.grounds.dialogue.core.definition

import gg.grounds.dialogue.core.definition.DialogueDefinition.Capabilities
import gg.grounds.dialogue.core.definition.DialogueDefinition.Interaction
import gg.grounds.dialogue.core.definition.DialogueDefinition.LocaleSpec
import gg.grounds.dialogue.core.definition.DialogueDefinition.LookAway
import gg.grounds.dialogue.core.definition.DialogueDefinition.Node
import gg.grounds.dialogue.core.definition.DialogueDefinition.Presentation

/** Authoring path. Activation requires DialogueValidator. */
public class DialogueBuilder private constructor(private val id: String) {
    private var version = "1.0.0"
    private var entry = "start"
    private var locales = LocaleSpec("en", listOf("en"))
    private var capabilities = Capabilities(emptySet(), emptySet())
    private var interaction = Interaction(LookAway(true, 110.0, 600, 95.0), 6.0)
    private var presentation = Presentation("none", "none", "none", emptySet())
    private val nodes = LinkedHashMap<String, Node>()

    /** Sets the authored content version and returns this mutable builder. */
    public fun version(value: String): DialogueBuilder = apply { version = value }

    /** Sets the entry node ID; graph existence and reachability are checked by validation. */
    public fun entry(value: String): DialogueBuilder = apply { entry = value }

    /** Sets the default locale and copies the supplied supported tags into the definition value. */
    public fun locales(defaultTag: String, vararg supported: String): DialogueBuilder = apply {
        locales = LocaleSpec(defaultTag, supported.asList())
    }

    /** Sets declared capabilities; this does not register host providers. */
    public fun capabilities(value: Capabilities): DialogueBuilder = apply { capabilities = value }

    /** Sets authored leave/range policy without starting input observation. */
    public fun interaction(value: Interaction): DialogueBuilder = apply { interaction = value }

    /** Sets authored presentation keys without acquiring a renderer. */
    public fun presentation(value: Presentation): DialogueBuilder = apply { presentation = value }

    /** Adds a node in insertion order; duplicate IDs throw IllegalArgumentException. */
    public fun node(id: String, node: Node): DialogueBuilder = apply {
        require(nodes.putIfAbsent(id, node) == null) { "DUPLICATE_NODE_ID: $id" }
    }

    /**
     * Creates a definition snapshot with its existing value checks. This does not validate the
     * graph against text/host catalogues or activate a runtime; pass it through DialogueValidator.
     */
    public fun build(): DialogueDefinition =
        DialogueDefinition(
            id,
            version,
            entry,
            locales,
            capabilities,
            interaction,
            presentation,
            nodes,
        )

    public companion object {
        /**
         * Creates a mutable authoring builder for the supplied dialogue ID, with the standard
         * defaults.
         */
        @JvmStatic public fun dialogue(id: String): DialogueBuilder = DialogueBuilder(id)
    }
}
