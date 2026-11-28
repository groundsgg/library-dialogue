package gg.grounds.dialogue.minestom.asset

import java.util.UUID
import java.util.WeakHashMap
import net.kyori.adventure.resource.ResourcePackStatus
import net.minestom.server.entity.Player

/** A pack must be registered before sending it; status packets cannot choose their own manifest. */
public class PackStateTracker {
    private data class Expected(
        val generation: Long,
        val id: UUID,
        val pin: String,
        val ready: Boolean,
    )

    private val current = WeakHashMap<Player, Expected>()
    private val used = WeakHashMap<Player, MutableSet<UUID>>()

    private data class ProxyConfirmation(
        val generation: Long,
        val revision: Long,
        val pin: String,
        val ready: Boolean,
    )

    private val proxy = WeakHashMap<Player, ProxyConfirmation>()

    /** The application supplies confirmations from its authenticated proxy connection. */
    @Synchronized
    public fun confirmProxyState(
        player: Player,
        generation: Long,
        revision: Long,
        pin: String,
        ready: Boolean,
    ): Boolean {
        require(generation >= 0 && revision > 0 && pin.matches(Regex("[a-f0-9]{64}"))) {
            "Invalid proxy pack confirmation"
        }
        val previous = proxy[player]
        if (
            previous != null && (revision <= previous.revision || generation < previous.generation)
        ) {
            return false
        }
        proxy[player] = ProxyConfirmation(generation, revision, pin, ready)
        return true
    }

    /**
     * Registers an expected pack before sending it. Older generations, reused UUIDs with different
     * identity, previously used UUIDs or register exhaustion throw; an identical registration is a
     * no-op.
     */
    @Synchronized
    public fun expect(player: Player, generation: Long, id: UUID, manifestPin: String) {
        require(generation >= 0) { "generation" }
        val old = current[player]
        if (old != null && generation < old.generation) {
            throw IllegalArgumentException("STALE_PACK_GENERATION")
        }
        if (old != null && old.id == id) {
            if (old.generation != generation || old.pin != manifestPin) {
                throw IllegalArgumentException("PACK_UUID_REUSED")
            }
            return
        }
        val history = used.computeIfAbsent(player) { HashSet() }
        if (id in history) throw IllegalArgumentException("PACK_UUID_REUSED")
        if (history.size >= 65536) throw IllegalArgumentException("PACK_REGISTER_FULL")
        history.add(id)
        current[player] = Expected(generation, id, manifestPin, false)
    }

    /**
     * Records only status matching the registered player/pack identity. The short overload uses the
     * existing expected generation/pin, so unsolicited status cannot choose its own manifest. Only
     * SUCCESSFULLY_LOADED marks readiness; this does not authenticate proxy sources.
     */
    @Synchronized
    public fun observe(
        player: Player,
        generation: Long,
        id: UUID,
        pin: String,
        status: ResourcePackStatus,
    ) {
        val expected = current[player]
        if (
            expected == null ||
                expected.generation != generation ||
                expected.id != id ||
                expected.pin != pin
        ) {
            return
        }
        current[player] =
            Expected(generation, id, pin, status == ResourcePackStatus.SUCCESSFULLY_LOADED)
    }

    /**
     * Records only status matching the registered player/pack identity. The short overload uses the
     * existing expected generation/pin, so unsolicited status cannot choose its own manifest. Only
     * SUCCESSFULLY_LOADED marks readiness; this does not authenticate proxy sources.
     */
    @Synchronized
    public fun observe(player: Player, id: UUID, status: ResourcePackStatus) {
        val expected = current[player]
        if (expected != null) observe(player, expected.generation, id, expected.pin, status)
    }

    /**
     * Returns readiness for an online player with the exact generation/pin. A recorded proxy
     * confirmation takes precedence over the native expected pack; this local query provides no
     * network-wide connection authentication.
     */
    @Synchronized
    public fun isReady(player: Player, generation: Long, pin: String): Boolean {
        if (!player.isOnline) return false
        val confirmed = proxy[player]
        if (confirmed != null) {
            return confirmed.generation == generation && confirmed.pin == pin && confirmed.ready
        }
        val expected = current[player]
        return expected != null &&
            expected.generation == generation &&
            expected.pin == pin &&
            expected.ready
    }

    /** Removes all expected, proxy and UUID-history state for this player at connection cleanup. */
    @Synchronized
    public fun forget(player: Player) {
        current.remove(player)
        proxy.remove(player)
        used.remove(player)
    }

    /** Clears all live pack/readiness and UUID-history state owned by this tracker. */
    @Synchronized
    public fun clear() {
        current.clear()
        proxy.clear()
        used.clear()
    }
}
