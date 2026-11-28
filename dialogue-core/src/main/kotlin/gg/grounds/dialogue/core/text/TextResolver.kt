package gg.grounds.dialogue.core.text

import gg.grounds.dialogue.core.definition.ArgumentValue
import java.util.concurrent.CompletionStage

public fun interface TextResolver {
    @JvmSuppressWildcards
    public class TextRequest(
        /** Text catalogue key, or null when no key is supplied; this is not resolved text. */
        @get:JvmName("key") public val key: String?,
        arguments: Map<String, ArgumentValue>,
        /** Locale context supplied to resolution, or null when absent. */
        @get:JvmName("locale") public val locale: LocaleContext?,
    ) {
        /** Unmodifiable snapshot of the supplied arguments. */
        @get:JvmName("arguments")
        public val arguments: Map<String, ArgumentValue> = java.util.Map.copyOf(arguments)

        override fun equals(other: Any?): Boolean =
            other is TextRequest &&
                key == other.key &&
                arguments == other.arguments &&
                locale == other.locale

        override fun hashCode(): Int {
            var hash = (key?.hashCode() ?: 0)
            hash = 31 * hash + arguments.hashCode()
            hash = 31 * hash + (locale?.hashCode() ?: 0)
            return hash
        }

        override fun toString(): String =
            "TextRequest[key=$key, arguments=$arguments, locale=$locale]"
    }

    /**
     * Resolves a key and scalar arguments into bounded plain text and its effective locale tag.
     * Core bounds waiting and fences obsolete results; providers may complete on another thread.
     * The request carries no cancellation handle, so an observation timeout does not cancel
     * provider work.
     */
    public fun resolve(request: TextRequest): CompletionStage<ResolvedText>

    public companion object {
        /**
         * Creates a resolver borrowing an already loaded catalogue. Each key tries the requested
         * tag, its language, the request fallback and then defaultTag; the result reports the tag
         * actually used. Substitution is single-pass plain text. Missing keys/arguments, invalid
         * Unicode or output limits complete the returned resolution stage exceptionally without
         * executing formatting or commands.
         */
        @JvmStatic
        public fun catalogue(catalog: TextCatalog, defaultTag: String): TextResolver =
            CatalogueTextResolver(catalog, defaultTag)
    }
}
