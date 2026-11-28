package gg.grounds.dialogue.minestom.channel

import gg.grounds.dialogue.core.port.OwnedResource
import java.util.concurrent.CompletionStage
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.minestom.server.entity.Player

/** Inject the application's shared coordinator when other plugins use the same native channels. */
public interface OutputChannels {
    public interface Lease<T> : OwnedResource {
        /**
         * Replaces output under this acquired lease and acknowledges the transport operation. The
         * lease owns cleanup and must fence writes after close; cancelling observation does not
         * release it. A failed write does not prove prior channel state remained intact.
         */
        public fun replace(value: T): CompletionStage<Void>
    }

    public interface HudLease : Lease<Component> {
        /** Coordinators that suppress a registered source must report it to its surface. */
        public fun visible(): Boolean = true
    }

    public interface EffectLease : Lease<List<@JvmSuppressWildcards Key>>

    /**
     * Acquires an owned HUD source for the exact local player/generation and priority. Share the
     * application coordinator when other plugins write the same channel; close the returned lease
     * without taking ownership of the player or instance.
     */
    public fun acquireHud(player: Player, generation: Long, priority: Int): HudLease

    /**
     * Acquires an owned post-effect source for the exact player/generation. Closing the lease
     * releases its contribution; the coordinator owns arbitration with other channel users.
     */
    public fun acquireEffects(player: Player, generation: Long): EffectLease

    /**
     * Reports whether this transport/coordinator can apply native post effects; it does not confirm
     * a particular player's resource-pack readiness.
     */
    public fun supportedEffects(): Boolean
}
