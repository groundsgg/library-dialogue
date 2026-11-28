package gg.grounds.dialogue.core.validation

public class ValidationReport(
    problems: List<Problem>,
    /** Validator-issued activation proof, or null when validation did not issue proof. */
    @get:JvmName("validated") public val validated: ValidatedDialogue?,
) {
    /** Unmodifiable snapshot of the validation problems. */
    @get:JvmName("problems") public val problems: List<Problem> = java.util.List.copyOf(problems)

    override fun equals(other: Any?): Boolean =
        other is ValidationReport && problems == other.problems && validated == other.validated

    override fun hashCode(): Int {
        var hash = problems.hashCode()
        hash = 31 * hash + (validated?.hashCode() ?: 0)
        return hash
    }

    override fun toString(): String = "ValidationReport[problems=$problems, validated=$validated]"

    public enum class Severity {
        ERROR,
        WARNING,
    }

    @JvmRecord
    public data class Problem(
        val code: String,
        val severity: Severity,
        val file: String?,
        val path: String?,
        val nodeId: String?,
        val message: String,
    )

    /** Returns true only when a validated value is present and no ERROR diagnostic remains. */
    public fun isValid(): Boolean =
        validated != null && problems.none { it.severity == Severity.ERROR }
}
