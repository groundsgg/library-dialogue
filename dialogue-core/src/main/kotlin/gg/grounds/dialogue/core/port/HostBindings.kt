package gg.grounds.dialogue.core.port

import gg.grounds.dialogue.core.text.TextResolver

@JvmSuppressWildcards
public class HostBindings(
    /** Host-supplied binding generation identity. */
    @get:JvmName("generation") public val generation: String,
    conditions: Map<String, ConditionProvider>,
    actions: Map<String, ActionHandler>,
    /** Host-owned outcome sink, or null when absent. */
    @get:JvmName("outcomes") public val outcomes: OutcomeSink?,
    /** Host-owned text resolver reference. */
    @get:JvmName("texts") public val texts: TextResolver,
    /** Host-owned renderer reference. */
    @get:JvmName("renderer") public val renderer: DialogueRenderer,
    /** Host-owned actor port, or null when absent. */
    @get:JvmName("actors") public val actors: ActorPort?,
    capabilities: Set<String>,
) {
    /** Unmodifiable condition-ID map retaining the host-owned provider references. */
    @get:JvmName("conditions")
    public val conditions: Map<String, ConditionProvider> = java.util.Map.copyOf(conditions)
    /** Unmodifiable action-ID map retaining the host-owned handler references. */
    @get:JvmName("actions")
    public val actions: Map<String, ActionHandler> = java.util.Map.copyOf(actions)
    /** Unmodifiable snapshot of host capability IDs. */
    @get:JvmName("capabilities")
    public val capabilities: Set<String> = java.util.Set.copyOf(capabilities)

    override fun equals(other: Any?): Boolean =
        other is HostBindings &&
            generation == other.generation &&
            conditions == other.conditions &&
            actions == other.actions &&
            outcomes == other.outcomes &&
            texts == other.texts &&
            renderer == other.renderer &&
            actors == other.actors &&
            capabilities == other.capabilities

    override fun hashCode(): Int {
        var hash = generation.hashCode()
        hash = 31 * hash + conditions.hashCode()
        hash = 31 * hash + actions.hashCode()
        hash = 31 * hash + (outcomes?.hashCode() ?: 0)
        hash = 31 * hash + texts.hashCode()
        hash = 31 * hash + renderer.hashCode()
        hash = 31 * hash + (actors?.hashCode() ?: 0)
        hash = 31 * hash + capabilities.hashCode()
        return hash
    }

    override fun toString(): String =
        "HostBindings[generation=$generation, conditions=$conditions, actions=$actions, outcomes=$outcomes, texts=$texts, renderer=$renderer, actors=$actors, capabilities=$capabilities]"
}
