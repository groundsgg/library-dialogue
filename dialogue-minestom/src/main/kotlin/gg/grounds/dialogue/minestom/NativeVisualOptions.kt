package gg.grounds.dialogue.minestom

import java.time.Duration

/**
 * Immutable complete native visual settings. Construction and [copy] validate values without
 * parsing raw preferences, checking resources, or applying effects. Applying a value replaces all
 * five visual keys; retain neighboring settings with [copy] when editing one field.
 *
 * Java reads components through `options.npcVerticalOffsetBlocks()`, `options.hideHud()`,
 * `options.vignette()`, `options.npcBackdrop()` and `options.npcEffectsFade()`. For example,
 * `NativeVisualOptions.defaults().npcEffectsFade()` returns `Duration.ZERO`. Use these record-style
 * method names even when generated property summaries display JavaBean getter names.
 *
 * @property npcVerticalOffsetBlocks finite positive-world-Y NPC offset in blocks, from 0 through 16
 *   inclusive; defaults to zero.
 * @property hideHud whether native surfaces request HUD coverage; defaults to false.
 * @property vignette whether native surfaces request the vignette effect; defaults to false.
 * @property npcBackdrop whether NPC presentation requests its backdrop; defaults to false.
 * @property npcEffectsFade NPC vignette transition duration, whole milliseconds from zero through
 *   one second inclusive; defaults to zero. This does not configure HUD, panel, or backdrop fades
 *   and does not guarantee that a close transition runs.
 * @throws IllegalArgumentException if the offset is nonfinite or outside 0..16, or the duration is
 *   negative, exceeds one second, or contains a fraction of a millisecond.
 */
@JvmRecord
public data class NativeVisualOptions(
    public val npcVerticalOffsetBlocks: Double = 0.0,
    public val hideHud: Boolean = false,
    public val vignette: Boolean = false,
    public val npcBackdrop: Boolean = false,
    public val npcEffectsFade: Duration = Duration.ZERO,
) {
    init {
        require(npcVerticalOffsetBlocks.isFinite() && npcVerticalOffsetBlocks in 0.0..16.0) {
            "Invalid NPC vertical offset"
        }
        require(
            !npcEffectsFade.isNegative &&
                npcEffectsFade <= Duration.ofSeconds(1) &&
                npcEffectsFade.nano % 1_000_000 == 0
        ) {
            "NPC effects fade requires whole milliseconds from zero through one second"
        }
    }

    /** Java-accessible factories for complete native visual settings. */
    public companion object {
        /** Returns zero offset, disabled visual flags and zero fade for a complete visual reset. */
        @JvmStatic public fun defaults(): NativeVisualOptions = NativeVisualOptions()
    }
}
