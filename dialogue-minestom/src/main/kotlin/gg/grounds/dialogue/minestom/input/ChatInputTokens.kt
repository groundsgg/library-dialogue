package gg.grounds.dialogue.minestom.input

import gg.grounds.dialogue.minestom.MinestomConnectionScope
import java.security.SecureRandom
import java.util.Base64
import java.util.HashMap
import java.util.Optional
import java.util.function.LongSupplier
import net.minestom.server.entity.Player

/**
 * Opaque capabilities issued for one published semantic section and concrete scope owner.
 * Resolution checks the exact player reference, generation and online state, plus expiry and the
 * current target's session/revision/visit/surface/choice. It intentionally does not use the scope's
 * validity/instance predicate. Rebase preserves the original expiry; close callers clear the store
 * and retire its target registry. Never share a store across sessions or registries.
 */
public class ChatInputTokens(
    private val scope: MinestomConnectionScope,
    private val targets: SurfaceInputTargets,
    private val clock: LongSupplier,
) {
    internal fun requireOwner(scope: MinestomConnectionScope, targets: SurfaceInputTargets) {
        require(this.scope === scope && this.targets === targets) { "Chat token owner mismatch" }
    }

    @JvmRecord private data class Issued(val target: TargetSnapshot.Target, val expires: Long)

    private val random = SecureRandom()
    private val tokens = HashMap<String, Issued>()

    /**
     * Issues a random capability for this snapshot's session/revision/visit/surface and optional
     * offered choice. Tokens expire after 30 seconds of the injected nanosecond clock; issuance
     * rejects unoffered choices and more than 64 unexpired entries. This does not publish targets.
     */
    public fun issue(choiceId: String?, snapshot: TargetSnapshot): String {
        val now = clock.asLong
        return synchronized(this) { issueAt(choiceId, snapshot, now) }
    }

    private fun issueAt(choiceId: String?, snapshot: TargetSnapshot, now: Long): String {
        if (choiceId != null && !snapshot.choices.containsKey(choiceId)) {
            throw IllegalArgumentException("UNISSUED_CHOICE")
        }
        tokens.values.removeIf { it.expires < now }
        if (tokens.size >= 64) throw IllegalStateException("CHAT_TOKEN_LIMIT")
        val bytes = ByteArray(16)
        var token: String
        do {
            random.nextBytes(bytes)
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        } while (tokens.containsKey(token))
        tokens[token] =
            Issued(
                TargetSnapshot.Target(
                    snapshot.sessionId,
                    snapshot.renderRevision,
                    snapshot.nodeVisitId,
                    snapshot.surfaceGeneration,
                    choiceId,
                ),
                now + 30_000_000_000L,
            )
        return token
    }

    /**
     * Returns a target only for the exact scope player reference/generation, online state,
     * unexpired token and current matching registry section. Resolution is non-consuming and
     * deliberately does not test scope validity/instance; close owners must clear tokens and retire
     * targets.
     */
    public fun resolve(
        player: Player,
        generation: Long,
        token: String,
    ): Optional<TargetSnapshot.Target> {
        if (scope.player !== player || scope.generation != generation || !player.isOnline) {
            return Optional.empty()
        }
        val now = clock.asLong
        return synchronized(this) { resolveAt(token, now) }
    }

    private fun resolveAt(token: String, now: Long): Optional<TargetSnapshot.Target> {
        val issued = tokens[token]
        val current = targets.current()
        if (issued == null || current == null || issued.expires < now) return Optional.empty()
        val target = issued.target
        if (
            target.sessionId != current.sessionId ||
                target.nodeVisitId != current.nodeVisitId ||
                target.renderRevision != current.renderRevision ||
                target.surfaceGeneration != current.surfaceGeneration ||
                (target.choiceId != null && !current.choices.containsKey(target.choiceId))
        ) {
            return Optional.empty()
        }
        return Optional.of(target)
    }

    /**
     * Only identical semantic sections may reuse tokens while the core advances its reveal
     * revision.
     */
    @Synchronized
    public fun rebase(snapshot: TargetSnapshot) {
        tokens.replaceAll { _, issued ->
            Issued(
                TargetSnapshot.Target(
                    snapshot.sessionId,
                    snapshot.renderRevision,
                    snapshot.nodeVisitId,
                    snapshot.surfaceGeneration,
                    issued.target.choiceId,
                ),
                issued.expires,
            )
        }
    }

    /**
     * Removes this store's capabilities. It does not retire the separate target registry or stop
     * Core.
     */
    @Synchronized
    public fun clear() {
        tokens.clear()
    }
}
