package gg.grounds.dialogue.presentation

import java.time.Duration

class DialogueTheme(
    /** Host-supplied theme identity. */
    @get:JvmName("id") public val id: String,
    colours: Map<String, Int>,
    /** Finite selected-widget scale, between 1.0 and 2.0 inclusive. */
    @get:JvmName("selectedScale") public val selectedScale: Double,
    /** Nonnegative visual transition duration. */
    @get:JvmName("transition") public val transition: Duration,
) {
    /** Unmodifiable snapshot of named colour values. */
    @get:JvmName("colours") public val colours: Map<String, Int> = java.util.Map.copyOf(colours)

    init {
        require(selectedScale.isFinite() && selectedScale in 1.0..2.0 && !transition.isNegative) {
            "Invalid visual transition"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is DialogueTheme &&
            id == other.id &&
            colours == other.colours &&
            selectedScale == other.selectedScale &&
            transition == other.transition

    override fun hashCode(): Int =
        ((id.hashCode() * 31 + colours.hashCode()) * 31 + selectedScale.hashCode()) * 31 +
            transition.hashCode()

    override fun toString(): String =
        "DialogueTheme[id=$id, colours=$colours, selectedScale=$selectedScale, transition=$transition]"

    companion object {
        @JvmStatic
        fun hudPrototype(): DialogueTheme =
            DialogueTheme(
                "hud-prototype-v1",
                mapOf(
                    "text" to 0xf3eee4,
                    "selected" to 0xffcd75,
                    "muted" to 0xbac5cf,
                    "hint" to 0x9ba9b7,
                ),
                1.0,
                Duration.ZERO,
            )

        @JvmStatic
        fun neutral(): DialogueTheme =
            DialogueTheme(
                "neutral-v1",
                mapOf(
                    "text" to 0xf3eee4,
                    "selected" to 0xffcd75,
                    "muted" to 0x9ba9b7,
                    "panel" to 0x152335,
                ),
                1.08,
                Duration.ofMillis(150),
            )
    }
}
