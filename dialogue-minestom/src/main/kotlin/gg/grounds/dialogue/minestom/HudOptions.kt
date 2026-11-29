package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.presentation.LayoutProfile

/**
 * Immutable complete native HUD layout settings. Applying this value replaces both HUD keys;
 * changing one setting while retaining the other can use [copy]. It does not select a surface.
 *
 * Java reads components through `options.choicePlacement()` and `options.style()`. For example,
 * `HudOptions.defaults().choicePlacement()` returns `BELOW`. Use these record-style method names
 * even when generated property summaries display JavaBean getter names.
 *
 * @property choicePlacement answer placement; defaults to [LayoutProfile.ChoicePlacement.BELOW].
 * @property style HUD backdrop style; defaults to [LayoutProfile.Style.HUD]. PANELS is unsupported.
 * @throws IllegalArgumentException if [style] is [LayoutProfile.Style.PANELS].
 */
@JvmRecord
public data class HudOptions(
    public val choicePlacement: LayoutProfile.ChoicePlacement = LayoutProfile.ChoicePlacement.BELOW,
    public val style: LayoutProfile.Style = LayoutProfile.Style.HUD,
) {
    init {
        require(style != LayoutProfile.Style.PANELS) { "HUD style required" }
    }

    /** Java-accessible factories for complete HUD settings. */
    public companion object {
        /** Returns below-placement, shared-backdrop settings for an explicit complete HUD reset. */
        @JvmStatic public fun defaults(): HudOptions = HudOptions()
    }
}
