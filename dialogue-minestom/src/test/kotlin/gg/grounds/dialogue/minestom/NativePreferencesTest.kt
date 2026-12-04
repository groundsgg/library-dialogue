package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.minestom.render.VisualOptions
import gg.grounds.dialogue.presentation.LayoutProfile
import java.time.Duration
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class NativePreferencesTest {
    private val raw =
        mapOf(
            "hudChoices" to "broken-choice",
            "hudStyle" to "broken-style",
            "npcVerticalOffset" to "NaN",
            "hideHud" to "INVALID-HIDE",
            "vignette" to "INVALID-VIGNETTE",
            "npcBackdrop" to "INVALID-BACKDROP",
            "npcEffectsFadeMs" to "fractional-fade",
            "typingSound" to "TRUE",
            "choiceSounds" to "invalid-sound",
            "npcChoiceGap" to "12.25",
            "npcChoiceAngle" to "bad-angle",
            "extension:effect" to "  KEEP Case and whitespace  ",
        )

    private fun base(effects: Map<String, String> = raw) =
        PresentationPreferences("extension:surface", Duration.ofMillis(57), true, effects)

    @Test
    fun overlaysPreserveOptionalMessageDurations() {
        val timed = base().withMessageDurations(mapOf("start" to Duration.ofSeconds(3)))
        val overlays =
            listOf(
                NativePreferences.withHud(timed, HudOptions.defaults()),
                NativePreferences.withVisuals(timed, NativeVisualOptions.defaults()),
                NativePreferences.withSounds(timed, NativeSoundOptions.defaults()),
                NativePreferences.withNpcPanel(timed, NpcPanelOptions(12.0, 12.0)),
            )
        overlays.forEach { assertEquals(timed.messageDurations, it.messageDurations) }
    }

    @Test
    fun eachDefaultOverlayReplacesItsWholeGroupAndPreservesEveryOtherRawValue() {
        val cases =
            listOf(
                NativePreferences.withHud(base(), HudOptions.defaults()) to
                    mapOf(
                        "hudChoices" to "below",
                        "hudStyle" to "shared",
                    ),
                NativePreferences.withVisuals(base(), NativeVisualOptions.defaults()) to
                    mapOf(
                        "npcVerticalOffset" to "0.0",
                        "hideHud" to "false",
                        "vignette" to "false",
                        "npcBackdrop" to "false",
                        "npcEffectsFadeMs" to "0",
                    ),
                NativePreferences.withSounds(base(), NativeSoundOptions.defaults()) to
                    mapOf(
                        "typingSound" to "false",
                        "choiceSounds" to "false",
                    ),
                NativePreferences.withNpcPanel(base(), NpcPanelOptions(12.0, 12.0)) to
                    mapOf(
                        "npcChoiceGap" to "12.0",
                        "npcChoiceAngle" to "12.0",
                    ),
            )
        for ((result, selectedGroup) in cases) {
            assertEquals(raw + selectedGroup, result.effects)
            assertEquals("extension:surface", result.surfaceKey)
            assertEquals(Duration.ofMillis(57), result.graphemeDelay)
            assertEquals(true, result.reducedMotion)
        }
    }

    @Test
    fun overlaysCannotMutateBaseInputOrPreviouslyReturnedEffects() {
        val input = raw.toMutableMap()
        val original = base(input)
        val visual = NativeVisualOptions(0.35, true, true, true, Duration.ofMillis(250))
        val first = NativePreferences.withVisuals(original, visual)
        val firstEffects = first.effects.toMap()
        input.clear()
        val second = NativePreferences.withSounds(first, NativeSoundOptions(true, true))
        assertEquals(raw, original.effects)
        assertEquals(firstEffects, first.effects)
        assertEquals(
            firstEffects + mapOf("typingSound" to "true", "choiceSounds" to "true"),
            second.effects,
        )
        assertNotSame(original, first)
        assertNotSame(original.effects, first.effects)
        assertNotSame(first.effects, second.effects)
        assertThrows<UnsupportedOperationException> {
            (first.effects as MutableMap<String, String>)["extension:effect"] = "mutated"
        }
        assertEquals(raw, original.effects)
    }

    @Test
    fun disjointGroupsCommuteAndRepeatedGroupIsIdempotentAndLastWins() {
        val operations: List<(PresentationPreferences) -> PresentationPreferences> =
            listOf(
                {
                    NativePreferences.withHud(
                        it,
                        HudOptions(
                            LayoutProfile.ChoicePlacement.LEFT,
                            LayoutProfile.Style.HUD_CARDS,
                        ),
                    )
                },
                {
                    NativePreferences.withVisuals(
                        it,
                        NativeVisualOptions(0.35, false, true, true, Duration.ofMillis(250)),
                    )
                },
                { NativePreferences.withSounds(it, NativeSoundOptions(true, true)) },
                { NativePreferences.withNpcPanel(it, NpcPanelOptions(24.5, 30.0)) },
            )
        val expected =
            base(
                mapOf(
                    "hudChoices" to "left",
                    "hudStyle" to "cards",
                    "npcVerticalOffset" to "0.35",
                    "hideHud" to "false",
                    "vignette" to "true",
                    "npcBackdrop" to "true",
                    "npcEffectsFadeMs" to "250",
                    "typingSound" to "true",
                    "choiceSounds" to "true",
                    "npcChoiceGap" to "24.5",
                    "npcChoiceAngle" to "30.0",
                    "extension:effect" to "  KEEP Case and whitespace  ",
                )
            )
        for (a in operations.indices) for (b in operations.indices) {
            if (a != b)
                assertEquals(
                    operations[a](operations[b](base())),
                    operations[b](operations[a](base())),
                )
            assertEquals(operations[a](base()), operations[a](operations[a](base())))
        }
        assertEquals(expected, operations.fold(base()) { value, operation -> operation(value) })
        val configured =
            NativePreferences.withVisuals(
                base(),
                NativeVisualOptions(1.0, true, true, true, Duration.ofSeconds(1)),
            )
        assertEquals(
            NativePreferences.withVisuals(base(), NativeVisualOptions.defaults()),
            NativePreferences.withVisuals(configured, NativeVisualOptions.defaults()),
        )
    }

    @Test
    fun preservedMalformedVisualsStillProduceLegacyDiagnosticsInTheExistingParser() {
        val untouched = NativePreferences.withSounds(base(), NativeSoundOptions(true, true))
        val diagnostics = mutableListOf<String>()
        for (key in listOf("hideHud", "vignette", "npcBackdrop")) {
            assertFalse(VisualOptions.enabled(untouched, key) { diagnostics += it })
        }
        assertEquals(
            listOf(
                "INVALID_EFFECT_VALUE:hideHud",
                "INVALID_EFFECT_VALUE:vignette",
                "INVALID_EFFECT_VALUE:npcBackdrop",
            ),
            diagnostics,
        )
        val reset = NativePreferences.withVisuals(untouched, NativeVisualOptions.defaults())
        diagnostics.clear()
        assertFalse(VisualOptions.enabled(reset, "vignette") { diagnostics += it })
        assertEquals(emptyList<String>(), diagnostics)
    }

    @Test
    fun hudChoiceSerializationUsesRootLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val result =
                NativePreferences.withHud(
                    base(),
                    HudOptions(LayoutProfile.ChoicePlacement.RIGHT, LayoutProfile.Style.HUD_SPLIT),
                )
            assertEquals("right", result.effects["hudChoices"])
            assertEquals("split", result.effects["hudStyle"])
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun panelOverlayCanBeConsumedByExistingParserWithoutRepairingOtherGroups() {
        val result = NativePreferences.withNpcPanel(base(), NpcPanelOptions(24.5, 30.0))
        assertEquals(NpcPanelOptions(24.5, 30.0), NpcPanelOptions.from(result))
        assertEquals("NaN", result.effects["npcVerticalOffset"])
        assertEquals("INVALID-VIGNETTE", result.effects["vignette"])
    }
}
