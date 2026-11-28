package gg.grounds.dialogue.minestom.render

import kotlin.math.abs
import kotlin.math.round
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.TextColor

/** Spatial fade over the ordinary bottom HUD area; no game-state or world-time mutation. */
public class HudCoverage private constructor() {
    public companion object {
        /** Returns the fixed 128 GUI-pixel fade extent used by the bundled HUD mask. */
        @JvmStatic public fun fadeGuiPixels(): Int = 128

        /**
         * Prepends the bundled spatial fade mask when visible, then preserves the HUD component.
         * Coordinates use supported half-pixel raster positions; invalid/out-of-range spacing
         * throws. This computes a component and does not mutate game state or send output.
         */
        @JvmStatic
        public fun compose(hud: Component, canvasWidth: Double, visible: Boolean): Component {
            if (!visible) return hud
            val width = 256 * 128
            val start = (canvasWidth - width) / 2
            return shift(start)
                .append(
                    Component.text("\ue200\uf800".repeat(128))
                        .font(Key.key("dialogue:mask"))
                        .color(TextColor.color(0xffffff))
                        .shadowColor(ShadowColor.none())
                )
                .append(shift(-start - width))
                .append(hud)
        }

        private fun shift(pixels: Double): Component {
            val amount = abs(pixels).toInt()
            require(abs(pixels) <= 32767 && pixels * 2 == round(pixels * 2)) {
                "UNSUPPORTED_RASTER"
            }
            val value = StringBuilder()
            for (index in 0 until 16) {
                if (amount and (1 shl index) != 0)
                    value.appendCodePoint((if (pixels >= 0) 0xf810 else 0xf830) + index)
            }
            if (abs(pixels) - amount != 0.0)
                value.appendCodePoint(if (pixels >= 0) 0xf801 else 0xf802)
            return Component.text(value.toString())
                .font(Key.key("dialogue:spacing"))
                .shadowColor(ShadowColor.none())
        }
    }
}
