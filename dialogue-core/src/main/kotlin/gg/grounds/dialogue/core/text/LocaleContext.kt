package gg.grounds.dialogue.core.text

import java.util.Locale

public class LocaleContext(
    tag: String,
    /** Nonnegative locale context revision. */
    @get:JvmName("revision") public val revision: Long,
    fallbackTag: String,
) {
    /** Normalized BCP 47 context tag; catalogue support is not implied. */
    @get:JvmName("tag") public val tag: String = normalize(tag)
    /** Normalized BCP 47 fallback context tag; catalogue support is not implied. */
    @get:JvmName("fallbackTag") public val fallbackTag: String = normalize(fallbackTag)

    init {
        require(revision >= 0) { "Negative locale revision" }
    }

    override fun equals(other: Any?): Boolean =
        other is LocaleContext &&
            tag == other.tag &&
            revision == other.revision &&
            fallbackTag == other.fallbackTag

    override fun hashCode(): Int {
        var hash = tag.hashCode()
        hash = 31 * hash + revision.hashCode()
        hash = 31 * hash + fallbackTag.hashCode()
        return hash
    }

    override fun toString(): String =
        "LocaleContext[tag=$tag, revision=$revision, fallbackTag=$fallbackTag]"

    private companion object {
        /**
         * Normalizes a language tag through Locale.forLanguageTag. This does not check membership
         * in a dialogue or text catalogue and does not guarantee that translations exist for the
         * tag.
         */
        fun normalize(tag: String): String {
            val locale = Locale.Builder().setLanguageTag(tag).build()
            require(locale.language.isNotEmpty()) { "Empty locale" }
            return locale.toLanguageTag()
        }
    }
}
