package gg.grounds.dialogue.core.definition

import java.math.BigDecimal

/** Safe scalar arguments. They never carry commands or executable formatting. */
public sealed interface ArgumentValue {
    @JvmRecord public data class Text(val value: String) : ArgumentValue

    public class Number(value: BigDecimal) : ArgumentValue {
        /** Decimal value normalized with BigDecimal.stripTrailingZeros. */
        @get:JvmName("value") public val value: BigDecimal = value.stripTrailingZeros()

        override fun equals(other: Any?): Boolean = other is Number && value == other.value

        override fun hashCode(): Int {
            var hash = value.hashCode()
            return hash
        }

        override fun toString(): String = "Number[value=$value]"
    }

    @JvmRecord public data class Flag(val value: Boolean) : ArgumentValue

    public enum class Nil : ArgumentValue {
        INSTANCE
    }

    public companion object {
        /**
         * Wraps a scalar as an authoring argument; numeric values use the normalized decimal
         * variant.
         */
        @JvmStatic public fun of(value: String): ArgumentValue = Text(value)

        /**
         * Wraps a scalar as an authoring argument; numeric values use the normalized decimal
         * variant.
         */
        @JvmStatic public fun of(value: Boolean): ArgumentValue = Flag(value)

        /**
         * Wraps a scalar as an authoring argument; numeric values use the normalized decimal
         * variant.
         */
        @JvmStatic public fun of(value: Long): ArgumentValue = Number(BigDecimal.valueOf(value))
    }
}
