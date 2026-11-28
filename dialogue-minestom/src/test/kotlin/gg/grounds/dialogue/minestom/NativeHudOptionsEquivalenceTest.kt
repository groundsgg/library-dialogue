package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueStartResult
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.presentation.LayoutProfile
import java.time.Duration
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.minestom.testing.Env
import net.minestom.testing.EnvTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@EnvTest
internal class NativeHudOptionsEquivalenceTest {
    @Test
    fun typedOptionsMatchExistingRawHudOutputWithoutChangingTheVisitOrSelection(env: Env) {
        NativeReviewRegressionTest.F(env, 7).use { fixture ->
            val ticket = fixture.start("hud", false)
            val handle =
                (NativeReviewRegressionTest.done(env, ticket.result())
                        as DialogueStartResult.Started)
                    .handle
            val visit = handle.snapshot().nodeVisitId
            val choice = handle.snapshot().selectedChoiceId
            val base =
                PresentationPreferences(
                    "hud",
                    Duration.ZERO,
                    false,
                    mapOf("extension:kept" to "value"),
                )
            val styles =
                listOf(
                    LayoutProfile.Style.HUD to "shared",
                    LayoutProfile.Style.HUD_SPLIT to "split",
                    LayoutProfile.Style.HUD_CARDS to "cards",
                )
            val placements =
                listOf(
                    LayoutProfile.ChoicePlacement.BELOW to "below",
                    LayoutProfile.ChoicePlacement.LEFT to "left",
                    LayoutProfile.ChoicePlacement.RIGHT to "right",
                )
            val serializer = GsonComponentSerializer.gson()
            for ((style, rawStyle) in styles) for ((placement, rawPlacement) in placements) {
                val raw =
                    PresentationPreferences(
                        "hud",
                        Duration.ZERO,
                        false,
                        mapOf(
                            "extension:kept" to "value",
                            "hudChoices" to rawPlacement,
                            "hudStyle" to rawStyle,
                        ),
                    )
                NativeReviewRegressionTest.done(env, handle.updatePreferences(raw))
                val rawOutput = serializer.serialize(fixture.hudFrames.last())
                val alternatePlacement = if (rawPlacement == "left") "right" else "left"
                NativeReviewRegressionTest.done(
                    env,
                    handle.updatePreferences(
                        PresentationPreferences(
                            "hud",
                            Duration.ZERO,
                            false,
                            mapOf(
                                "hudChoices" to alternatePlacement,
                                "hudStyle" to rawStyle,
                            ),
                        )
                    ),
                )
                val priorFrames = fixture.hudFrames.size
                NativeReviewRegressionTest.done(
                    env,
                    handle.updatePreferences(
                        NativePreferences.withHud(base, HudOptions(placement, style))
                    ),
                )
                assertTrue(fixture.hudFrames.size > priorFrames)
                assertEquals(rawOutput, serializer.serialize(fixture.hudFrames.last()))
                assertEquals(visit, handle.snapshot().nodeVisitId)
                assertEquals(choice, handle.snapshot().selectedChoiceId)
                assertEquals("hud", ticket.status().effectiveSurface)
            }
        }
    }
}
