package gg.grounds.dialogue.minestom

import java.time.Duration
import net.minestom.server.coordinate.Pos

/**
 * Borrows one host-owned scene speaker label for this request's native panel. Calls run on the
 * native owner's serialized scheduler, after owner/pack validation; implementations must not block.
 * Positions are world coordinates in blocks, yaw is degrees and pitch is zero. Duration is the
 * requested nonnegative client interpolation time; zero means immediate (including Reduced Motion).
 * The host retains entity ownership and must keep other connections' state unchanged.
 */
public fun interface SceneNameplateMotion {
    /**
     * Acquires an exclusive pose at [position]. Null declines without side effects and selects the
     * native heading/hide fallback. A thrown failure fails native output. A returned lease belongs
     * to the SDK until close, including acquisition racing cancellation; the SDK never removes the
     * host entity. No NPC or Scene implementation is required.
     */
    public fun rise(position: Pos, duration: Duration): Lease?

    /** Connection-specific pose ownership; retain the same host entity throughout this lease. */
    public interface Lease : AutoCloseable {
        /** Updates the existing pose for accepted content/follow movement; units match [rise]. */
        public fun update(position: Pos, duration: Duration)

        /**
         * Restores the ordinary shared pose after native panels retire. Must be idempotent and safe
         * after host invalidation; the host may animate its return. Failure joins cleanup.
         */
        override fun close(): Unit
    }
}
