package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.presentation.LayoutProfile
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class NativeOptionValuesTest {
    @Test
    fun hudRejectsPanelStyleAtConstructionAndCopy() {
        assertThrows<IllegalArgumentException> { HudOptions(style = LayoutProfile.Style.PANELS) }
        assertThrows<IllegalArgumentException> {
            HudOptions.defaults().copy(style = LayoutProfile.Style.PANELS)
        }
    }

    @Test
    fun visualOffsetRejectsNonfiniteAndOutOfBoundsAtConstructionAndCopy() {
        val original = NativeVisualOptions(npcVerticalOffsetBlocks = 0.35)
        for (offset in
            listOf(
                -0.001,
                16.001,
                Double.NaN,
                Double.NEGATIVE_INFINITY,
                Double.POSITIVE_INFINITY,
            )) {
            assertThrows<IllegalArgumentException> {
                NativeVisualOptions(npcVerticalOffsetBlocks = offset)
            }
            assertThrows<IllegalArgumentException> {
                original.copy(npcVerticalOffsetBlocks = offset)
            }
        }
        assertEquals(0.35, original.npcVerticalOffsetBlocks)
        for (offset in listOf(0.0, 16.0)) {
            assertEquals(
                offset,
                NativeVisualOptions(npcVerticalOffsetBlocks = offset).npcVerticalOffsetBlocks,
            )
        }
    }

    @Test
    fun fadeRejectsNegativeFractionalAndExcessiveDurationsWithoutOverflow() {
        val original = NativeVisualOptions(npcEffectsFade = Duration.ofMillis(250))
        val invalid =
            listOf(
                Duration.ofNanos(-1),
                Duration.ofMillis(-1),
                Duration.ofNanos(1),
                Duration.ofNanos(999_999),
                Duration.ofMillis(250).plusNanos(1),
                Duration.ofSeconds(1).minusNanos(1),
                Duration.ofSeconds(1).plusNanos(1),
                Duration.ofMillis(1001),
                Duration.ofSeconds(Long.MAX_VALUE, 999_999_999),
                Duration.ofSeconds(Long.MIN_VALUE),
            )
        for (fade in invalid) {
            assertThrows<IllegalArgumentException> { NativeVisualOptions(npcEffectsFade = fade) }
            assertThrows<IllegalArgumentException> { original.copy(npcEffectsFade = fade) }
        }
        assertEquals(Duration.ofMillis(250), original.npcEffectsFade)
    }

    @Test
    fun fadeAcceptsWholeMillisecondEndpointsAndNativeTransitionDurations() {
        for (millis in listOf(0L, 1L, 100L, 250L, 999L, 1000L)) {
            val fade = Duration.ofMillis(millis)
            assertEquals(fade, NativeVisualOptions(npcEffectsFade = fade).npcEffectsFade)
            assertEquals(
                fade,
                NativeVisualOptions.defaults().copy(npcEffectsFade = fade).npcEffectsFade,
            )
        }
    }

    @Test
    fun copyRetainsNeighboringVisualAndSoundChoices() {
        val visual = NativeVisualOptions(0.35, false, true, true, Duration.ofMillis(250))
        assertEquals(
            NativeVisualOptions(0.35, true, true, true, Duration.ofMillis(250)),
            visual.copy(hideHud = true),
        )
        assertEquals(
            NativeSoundOptions(true, true),
            NativeSoundOptions(true, false).copy(choiceSounds = true),
        )
        assertEquals(NativeVisualOptions(0.35, false, true, true, Duration.ofMillis(250)), visual)
    }
}
