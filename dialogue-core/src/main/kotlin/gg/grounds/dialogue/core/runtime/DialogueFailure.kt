package gg.grounds.dialogue.core.runtime

public open class DialogueFailure : RuntimeException {
    private val code: String

    public constructor(code: String, message: String?) : super(message) {
        this.code = code
    }

    public constructor(code: String, cause: Throwable?) : super(code, cause) {
        this.code = code
    }

    /**
     * Returns the stable machine-readable failure code; the exception message may contain detail.
     */
    public open fun code(): String = code
}
