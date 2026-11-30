package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.presentation.LayoutProfile
import java.util.Locale

/**
 * Complete native preference group overlays. Each operation returns a fresh immutable preference
 * value, preserving the base surface, grapheme delay, reduced motion and all unselected raw keys
 * exactly, including unknown or malformed values. The base is unchanged. Groups are disjoint and
 * commute by value; within one group the last overlay wins. No operation parses raw values, changes
 * surfaces, checks resources, or applies native output. Omit a call to leave a group untouched;
 * explicitly apply its default value to reset that entire group.
 */
public class NativePreferences private constructor() {
    /** Java-accessible complete-group overlay operations. */
    public companion object {
        /**
         * Replaces both `hudChoices` and `hudStyle` using [options], retaining every other base
         * field and effect. Placements use root-locale lowercase; HUD/HUD_SPLIT/HUD_CARDS encode
         * shared/split/cards. This is a complete HUD group, not a one-field patch.
         */
        @JvmStatic
        public fun withHud(
            base: PresentationPreferences,
            options: HudOptions,
        ): PresentationPreferences =
            overlay(
                base,
                mapOf(
                    "hudChoices" to options.choicePlacement.name.lowercase(Locale.ROOT),
                    "hudStyle" to
                        when (options.style) {
                            LayoutProfile.Style.HUD -> "shared"
                            LayoutProfile.Style.HUD_SPLIT -> "split"
                            LayoutProfile.Style.HUD_CARDS -> "cards"
                            LayoutProfile.Style.PANELS ->
                                throw IllegalArgumentException("HUD style required")
                        },
                ),
            )

        /**
         * Replaces `npcVerticalOffset`, `hideHud`, `vignette`, `npcBackdrop` and `npcEffectsFadeMs`
         * using the complete [options] value, retaining every other base field and effect. Fade
         * serializes validated whole milliseconds and currently affects NPC vignette transitions
         * only; it guarantees neither backdrop animation nor a close transition. Retain adjacent
         * settings with [NativeVisualOptions.copy] when changing one field.
         */
        @JvmStatic
        public fun withVisuals(
            base: PresentationPreferences,
            options: NativeVisualOptions,
        ): PresentationPreferences =
            overlay(
                base,
                mapOf(
                    "npcVerticalOffset" to options.npcVerticalOffsetBlocks.toString(),
                    "hideHud" to options.hideHud.toString(),
                    "vignette" to options.vignette.toString(),
                    "npcBackdrop" to options.npcBackdrop.toString(),
                    "npcEffectsFadeMs" to options.npcEffectsFade.toMillis().toString(),
                ),
            )

        /**
         * Replaces both `typingSound` and `choiceSounds` with lowercase Boolean strings from
         * [options], retaining every other base field and effect. Existing native sound playback
         * rules and the fixed sound profile remain unchanged; this does not enable chat sounds.
         */
        @JvmStatic
        public fun withSounds(
            base: PresentationPreferences,
            options: NativeSoundOptions,
        ): PresentationPreferences =
            overlay(
                base,
                mapOf(
                    "typingSound" to options.typingSound.toString(),
                    "choiceSounds" to options.choiceSounds.toString(),
                ),
            )

        /**
         * Replaces both `npcChoiceGap` and `npcChoiceAngle` from the validated [options] value
         * using standard Double strings, retaining every other base field and effect. Passing
         * `NpcPanelOptions(12.0, 12.0)` explicitly resets both keys to current native defaults.
         */
        @JvmStatic
        public fun withNpcPanel(
            base: PresentationPreferences,
            options: NpcPanelOptions,
        ): PresentationPreferences =
            overlay(
                base,
                mapOf(
                    "npcChoiceGap" to options.choiceGap.toString(),
                    "npcChoiceAngle" to options.choiceAngle.toString(),
                ),
            )

        private fun overlay(
            base: PresentationPreferences,
            group: Map<String, String>,
        ): PresentationPreferences {
            val merged = HashMap(base.effects)
            merged.putAll(group)
            return PresentationPreferences(
                    base.surfaceKey,
                    base.graphemeDelay,
                    base.reducedMotion,
                    merged,
                )
                .withMessageDurations(base.messageDurations)
        }
    }
}
