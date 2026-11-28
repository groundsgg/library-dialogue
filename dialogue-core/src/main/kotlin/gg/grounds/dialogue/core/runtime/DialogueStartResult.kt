package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.validation.ValidationReport.Problem

public sealed interface DialogueStartResult {
    @JvmRecord public data class Started(val handle: DialogueHandle) : DialogueStartResult

    public class Rejected(
        /** Rejection code, or null when no code is supplied. */
        @get:JvmName("code") public val code: String?,
        problems: List<Problem>,
    ) : DialogueStartResult {
        /** Unmodifiable snapshot of validation problems. */
        @get:JvmName("problems")
        public val problems: List<Problem> = java.util.List.copyOf(problems)

        override fun equals(other: Any?): Boolean =
            other is Rejected && code == other.code && problems == other.problems

        override fun hashCode(): Int {
            var hash = (code?.hashCode() ?: 0)
            hash = 31 * hash + problems.hashCode()
            return hash
        }

        override fun toString(): String = "Rejected[code=$code, problems=$problems]"
    }
}
