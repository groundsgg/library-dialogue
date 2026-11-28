package gg.grounds.dialogue.presentation

/** Metrics and glyph coverage are pinned to the same font asset as the eventual surface. */
public interface FontMetrics {
    /** Legacy and custom fonts opt out unless complete input glyph coverage is available. */
    public fun supportsControlGlyphs(): Boolean = false

    /** Foreground ink relative to the glyph origin; line advance remains independent. */
    @JvmRecord
    public data class InkBounds(val top: Double, val bottom: Double) {
        init {
            require(top.isFinite() && bottom.isFinite() && bottom >= top) {
                "Invalid glyph ink bounds"
            }
        }
    }

    /** Legacy/custom metrics retain line-box alignment unless they provide ink data. */
    public fun inkBounds(grapheme: String): InkBounds =
        if (
            grapheme.codePoints().allMatch {
                Character.isWhitespace(it) || Character.isSpaceChar(it)
            }
        ) {
            InkBounds(0.0, 0.0)
        } else {
            InkBounds(0.0, lineHeight())
        }

    /**
     * Returns horizontal advance for a complete grapheme in shared layout units. Layout requires a
     * finite nonnegative value; unavailable glyphs may throw IllegalArgumentException for fallback.
     */
    public fun width(grapheme: String): Double

    /** Returns the positive finite line advance in the same units as width and inkBounds. */
    public fun lineHeight(): Double

    /**
     * Returns the asset identity used to match metrics with the concrete output font. A matching
     * pin is metadata, not proof that a player has accepted a resource pack.
     */
    public fun pin(): String

    public companion object {
        /**
         * Returns the bundled pinned font metrics; no surface or client resource pack is acquired.
         */
        @JvmStatic public fun defaults(): FontMetrics = BundledFontMetrics.INSTANCE
    }
}
