package gg.grounds.dialogue.presentation

import gg.grounds.dialogue.core.text.Graphemes
import gg.grounds.dialogue.core.text.ResolvedText

/** Full-text layout remains fixed as the core reveals its grapheme prefix. */
public class TextLayout {
    @JvmRecord
    public data class TextLimits(val maxWidth: Double, val maxLines: Int) {
        init {
            require(maxWidth.isFinite() && maxWidth > 0 && maxLines in 1..1024) {
                "Invalid text layout bounds"
            }
        }
    }

    public class Line(
        startGrapheme: Int,
        graphemes: List<String>,
        advances: List<Double>,
        width: Double,
    ) {
        /** Zero-based grapheme offset of this line in the full resolved text. */
        @get:JvmName("startGrapheme") public val startGrapheme: Int = startGrapheme
        /** Unmodifiable snapshot of this line's grapheme clusters. */
        @get:JvmName("graphemes")
        public val graphemes: List<String> = java.util.List.copyOf(graphemes)
        /** Unmodifiable snapshot of the corresponding font advances in layout units. */
        @get:JvmName("advances") public val advances: List<Double> = java.util.List.copyOf(advances)
        /** Stored width in font layout units. */
        @get:JvmName("width") public val width: Double = width

        override fun equals(other: Any?): Boolean =
            other is Line &&
                startGrapheme == other.startGrapheme &&
                graphemes == other.graphemes &&
                advances == other.advances &&
                width == other.width

        override fun hashCode(): Int =
            ((startGrapheme * 31 + graphemes.hashCode()) * 31 + advances.hashCode()) * 31 +
                width.hashCode()

        override fun toString(): String =
            "Line[startGrapheme=$startGrapheme, graphemes=$graphemes, advances=$advances, width=$width]"
    }

    public class TextLayoutResult(
        lines: List<Line>,
        width: Double,
        height: Double,
        /** Layout problem code, or null for a valid layout. */
        @get:JvmName("problem") public val problem: String?,
    ) {
        /** Unmodifiable snapshot of the full text layout lines. */
        @get:JvmName("lines") public val lines: List<Line> = java.util.List.copyOf(lines)
        /** Stored width in font layout units. */
        @get:JvmName("width") public val width: Double = width
        /** Stored height in font layout units. */
        @get:JvmName("height") public val height: Double = height

        /** Returns whether this layout result has no problem code. */
        public fun isValid(): Boolean = problem == null

        /**
         * Clips each fixed full-text line to the revealed grapheme prefix without reflowing it.
         * Negative revealed counts throw; counts beyond the text reveal all lines.
         */
        public fun visible(revealed: Int): List<String> {
            require(revealed >= 0) { "Negative reveal" }
            return lines.map { line ->
                line.graphemes
                    .subList(
                        0,
                        minOf(line.graphemes.size, maxOf(0, revealed - line.startGrapheme)),
                    )
                    .joinToString("")
            }
        }

        override fun equals(other: Any?): Boolean =
            other is TextLayoutResult &&
                lines == other.lines &&
                width == other.width &&
                height == other.height &&
                problem == other.problem

        override fun hashCode(): Int =
            ((lines.hashCode() * 31 + width.hashCode()) * 31 + height.hashCode()) * 31 +
                (problem?.hashCode() ?: 0)

        override fun toString(): String =
            "TextLayoutResult[lines=$lines, width=$width, height=$height, problem=$problem]"
    }

    /**
     * Lays out the complete resolved text in the supplied font units before reveal clipping.
     * Returns a problem for unsupported glyphs, invalid metrics or layout overflow; bounds and
     * provider exceptions outside handled glyph failures can still throw. No output surface is
     * mutated.
     */
    public fun layout(
        text: ResolvedText,
        metrics: FontMetrics,
        limits: TextLimits,
    ): TextLayoutResult {
        val clusters = Graphemes.split(text.plain)
        val widths = ArrayList<Double>()
        val lineHeight = metrics.lineHeight()
        if (!lineHeight.isFinite() || lineHeight <= 0) return invalid("FONT_METRICS_INVALID")
        for (grapheme in clusters) {
            if (newline(grapheme)) {
                widths.add(0.0)
                continue
            }
            val width =
                try {
                    metrics.width(grapheme)
                } catch (_: IllegalArgumentException) {
                    return invalid("MISSING_GLYPH")
                }
            if (!width.isFinite() || width < 0) return invalid("FONT_METRICS_INVALID")
            if (width > limits.maxWidth) return invalid("LAYOUT_OVERFLOW")
            widths.add(width)
        }
        val lines = ArrayList<Line>()
        var start = 0
        while (start < clusters.size) {
            if (lines.size >= limits.maxLines) return invalid("LAYOUT_OVERFLOW")
            var end = start
            var lastSpace = -1
            var width = 0.0
            while (
                end < clusters.size &&
                    !newline(clusters[end]) &&
                    width + widths[end] <= limits.maxWidth
            ) {
                width += widths[end]
                if (clusters[end].isBlank()) lastSpace = end
                end++
            }
            if (end < clusters.size && !newline(clusters[end]) && lastSpace >= start) {
                end = lastSpace + 1
                width = (start until end).sumOf { widths[it] }
            }
            lines.add(Line(start, clusters.subList(start, end), widths.subList(start, end), width))
            start = end
            if (start < clusters.size && newline(clusters[start])) start++
        }
        if (clusters.isEmpty() || newline(clusters.last())) {
            if (lines.size >= limits.maxLines) return invalid("LAYOUT_OVERFLOW")
            lines.add(Line(clusters.size, emptyList(), emptyList(), 0.0))
        }
        return TextLayoutResult(
            lines,
            lines.maxOfOrNull { it.width } ?: 0.0,
            lines.size * lineHeight,
            null,
        )
    }

    public companion object {
        private fun newline(grapheme: String): Boolean =
            grapheme == "\n" || grapheme == "\r" || grapheme == "\r\n"

        private fun invalid(problem: String): TextLayoutResult =
            TextLayoutResult(emptyList(), 0.0, 0.0, problem)
    }
}
