package gg.grounds.dialogue.minestom.render

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import net.kyori.adventure.key.Key
import net.minestom.server.entity.Player

/** Explicit transport capability; the public 26.2 profile has no native post-effect packet. */
@JvmSuppressWildcards
public interface DialoguePostEffects {
    /** Returns whether this native transport implements post-effect writes. */
    public fun supported(): Boolean

    /**
     * Applies the supplied effect list for the player and acknowledges transport completion. The
     * caller owns channel arbitration and restoration; arbitrary completion observers have no
     * guaranteed instance-thread affinity.
     */
    public fun replace(player: Player, effects: List<Key>): CompletionStage<Void>

    public companion object {
        /**
         * Returns a transport reporting false whose writes fail with UnsupportedOperationException.
         */
        @JvmStatic
        public fun unsupported(): DialoguePostEffects =
            object : DialoguePostEffects {
                /** Returns whether this native transport implements post-effect writes. */
                override fun supported(): Boolean = false

                override fun replace(player: Player, effects: List<Key>): CompletionStage<Void> =
                    CompletableFuture.failedFuture(
                        UnsupportedOperationException("POST_EFFECT_UNSUPPORTED")
                    )
            }
    }
}
