package gg.grounds.dialogue.core.text

import java.util.regex.Pattern

public class Graphemes private constructor() {
    public companion object {
        private val cluster = Pattern.compile("\\X")

        /**
         * Splits text using the JDK Unicode extended-grapheme matcher; indices count grapheme
         * clusters, not UTF-16 code units or rendered pixels.
         */
        @JvmStatic
        public fun split(text: String): List<String> =
            cluster.matcher(text).results().map { it.group() }.toList()

        /**
         * Returns at most count complete grapheme clusters. A negative count throws
         * IllegalArgumentException.
         */
        @JvmStatic
        public fun reveal(text: String, count: Int): String {
            require(count >= 0) { "Negative reveal" }
            return split(text).take(count).joinToString("")
        }
    }
}
