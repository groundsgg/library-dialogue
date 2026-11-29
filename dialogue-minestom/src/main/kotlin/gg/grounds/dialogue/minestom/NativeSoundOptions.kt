package gg.grounds.dialogue.minestom

/**
 * Immutable complete native sound opt-ins for the existing fixed sound profile. Applying this value
 * replaces both sound keys; it does not change sound events, gain, pitch, or timing.
 *
 * Java reads components through `options.typingSound()` and `options.choiceSounds()`. For example,
 * `NativeSoundOptions.defaults().choiceSounds()` returns `false`. Use these record-style method
 * names even when generated property summaries display JavaBean getter names.
 *
 * @property typingSound whether native typing sounds are requested; defaults to false.
 * @property choiceSounds whether native accepted choice/confirmation sounds are requested; defaults
 *   to false. Existing surface, acceptance, and suppression rules still apply.
 */
@JvmRecord
public data class NativeSoundOptions(
    public val typingSound: Boolean = false,
    public val choiceSounds: Boolean = false,
) {
    /** Java-accessible factories for complete native sound settings. */
    public companion object {
        /** Returns both opt-ins disabled for an explicit complete sound reset. */
        @JvmStatic public fun defaults(): NativeSoundOptions = NativeSoundOptions()
    }
}
