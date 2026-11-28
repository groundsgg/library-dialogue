package gg.grounds.dialogue.minestom.render

import gg.grounds.dialogue.core.runtime.PresentationPreferences
import java.util.function.Consumer

/** Shared plain preference parsing, also used by NPC panels. */
public class VisualOptions private constructor() {
    public companion object {
        /**
         * Reads an effect as the exact string true or false, defaulting to false. Invalid values
         * invoke the borrowed diagnostic callback and return false; callback exceptions may
         * propagate.
         */
        @JvmStatic
        public fun enabled(
            preferences: PresentationPreferences,
            key: String,
            diagnostic: Consumer<String>,
        ): Boolean {
            val value = preferences.effects.getOrDefault(key, "false")
            if (value != "true" && value != "false") {
                diagnostic.accept("INVALID_EFFECT_VALUE:$key")
                return false
            }
            return value == "true"
        }
    }
}
