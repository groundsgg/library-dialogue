package gg.grounds.dialogue.core.runtime

import java.time.Duration

public class PresentationPreferences(
    @get:JvmName("surfaceKey") public val surfaceKey: String = "hud",
    @get:JvmName("graphemeDelay") public val graphemeDelay: Duration = Duration.ofMillis(35),
    @get:JvmName("reducedMotion") public val reducedMotion: Boolean = false,
    effects: Map<String, String> = emptyMap(),
) {
    @get:JvmName("effects") public val effects: Map<String, String> = java.util.Map.copyOf(effects)

    private var durationsByNode: Map<String, Duration> = emptyMap()

    /** Optional total reveal durations by message node ID; an immutable snapshot. */
    @get:JvmName("messageDurations")
    public val messageDurations: Map<String, Duration>
        get() = durationsByNode

    private constructor(
        base: PresentationPreferences,
        durations: Map<String, Duration>,
    ) : this(base.surfaceKey, base.graphemeDelay, base.reducedMotion, base.effects) {
        durationsByNode = java.util.Map.copyOf(durations)
    }

    /**
     * Returns a copy with total reveal durations for selected message nodes. Unlisted nodes use
     * graphemeDelay. Each duration must be positive and at most 60 seconds. Explicit zero
     * graphemeDelay still reveals immediately. Durations apply to the resolved localized text; they
     * neither play audio nor prevent skipping. Replaces any previous duration map.
     */
    public fun withMessageDurations(durations: Map<String, Duration>): PresentationPreferences {
        val snapshot = java.util.Map.copyOf(durations)
        require(
            snapshot.all { (node, duration) ->
                node.isNotBlank() &&
                    !duration.isNegative &&
                    !duration.isZero &&
                    duration <= Duration.ofSeconds(60)
            }
        ) {
            "Invalid message reveal duration"
        }
        return PresentationPreferences(this, snapshot)
    }

    init {
        require(!graphemeDelay.isNegative && graphemeDelay <= Duration.ofSeconds(60)) {
            "Invalid reveal delay"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PresentationPreferences &&
            surfaceKey == other.surfaceKey &&
            graphemeDelay == other.graphemeDelay &&
            reducedMotion == other.reducedMotion &&
            effects == other.effects &&
            messageDurations == other.messageDurations

    override fun hashCode(): Int {
        var hash = surfaceKey.hashCode()
        hash = 31 * hash + graphemeDelay.hashCode()
        hash = 31 * hash + reducedMotion.hashCode()
        hash = 31 * hash + effects.hashCode()
        return if (messageDurations.isEmpty()) hash else 31 * hash + messageDurations.hashCode()
    }

    override fun toString(): String =
        "PresentationPreferences[surfaceKey=$surfaceKey, graphemeDelay=$graphemeDelay, reducedMotion=$reducedMotion, effects=$effects${if (messageDurations.isEmpty()) "" else ", messageDurations=$messageDurations"}]"

    public companion object {
        /**
         * Returns the default hud preferences: 35 ms per grapheme, reduced motion off and no
         * effects.
         */
        @JvmStatic public fun defaults(): PresentationPreferences = PresentationPreferences()
    }
}
