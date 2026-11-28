package gg.grounds.dialogue.core

/**
 * SDK implementation linkage, not a supported application extension contract.
 *
 * Kotlin consumers must opt in explicitly. Java can still access the public JVM bytecode; that
 * availability does not provide application API guarantees. Compiled sibling SDK modules retain a
 * separately tested same-major linkage and lifecycle contract when their declared dependency
 * minimum is satisfied.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Dialogue SDK implementation API. Applications should use supported Dialogue APIs.",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS)
public annotation class InternalDialogueApi
