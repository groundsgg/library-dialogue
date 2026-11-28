package gg.grounds.dialogue.core.text

import gg.grounds.dialogue.core.definition.ArgumentValue
import java.util.concurrent.CompletionStage

fun interface TextResolver {
    @JvmSuppressWildcards
    class TextRequest(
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

    fun resolve(request: TextRequest): CompletionStage<ResolvedText>

    companion object {
        @JvmStatic
        fun catalogue(catalog: TextCatalog, defaultTag: String): TextResolver =
            CatalogueTextResolver(catalog, defaultTag)
    }
}
