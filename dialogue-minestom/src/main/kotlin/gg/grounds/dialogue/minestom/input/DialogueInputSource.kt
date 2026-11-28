package gg.grounds.dialogue.minestom.input

import gg.grounds.dialogue.core.runtime.InputResult
import gg.grounds.dialogue.minestom.render.NpcDialogueSurface
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import net.minestom.server.entity.Player

/**
 * Public output/input bridge for a custom native pipeline, implemented by the native renderer.
 *
 * Read [targets] at input admission and use its exact session, revision, visit and surface
 * generation. [browse] changes only the displayed viewport; Core still authorizes semantic input.
 * [refreshOutput] requests another acknowledged frame without restarting Core. A missing target
 * snapshot is stale input, even if an older frame remains visible.
 *
 * Chat capabilities belong to the store which issued the output. A renderer constructed without
 * that store returns an empty [resolveChat] result; the application may resolve through the exact
 * surface's store instead. Custom surface wrappers and callbacks must preserve scope/registry
 * ownership themselves because their wrapped native components cannot be inspected.
 */
public interface DialogueInputSource {
    /**
     * Returns the acknowledged effective surface key, or empty before an initial acknowledgement
     * when unsupported by this implementation. Read fresh state at input admission.
     */
    public fun effectiveSurface(): String = ""

    /**
     * Reports whether acknowledged output currently hides the hotbar. The default is false; this
     * query does not acquire or restore a HUD lease.
     */
    public fun hiddenHotbar(): Boolean = false

    /**
     * Requests another publication without restarting Core. The default does nothing; the native
     * renderer coalesces refreshes. This void notification is not a frame acknowledgement.
     */
    public fun refreshOutput() {}

    /**
     * Requests a presentation-only page for the exact displayed target snapshot; no Core selection
     * occurs. The default returns STALE. The native renderer can return STALE before any write when
     * the displayed view is no longer current. Pending browse requests share the last selected page
     * and its batch acknowledgement: ACCEPTED does not prove that this caller's requested offset
     * was drawn. A selected page rejected by the controller returns STALE after its frame write;
     * page staging or frame writing can instead fail the stage exceptionally.
     */
    public fun browse(displayed: TargetSnapshot, start: Int): CompletionStage<InputResult> =
        CompletableFuture.completedFuture(InputResult.STALE)

    /**
     * Returns the currently usable published input targets, or null when absent/stale. Read again
     * at admission and preserve exact session, revision, visit and surface generation; visible
     * older output alone does not authorize input. The native implementation may request a refresh
     * when absent.
     */
    public fun targets(): TargetSnapshot? = null

    /**
     * Returns current NPC world geometry when available; the default is null. Geometry is a live
     * query and does not replace freshness checks against the current target snapshot.
     */
    public fun npcGeometry(): NpcDialogueSurface.Geometry? = null

    /**
     * Resolves an opaque chat capability through its exact issuing store for this player reference
     * and generation. A native renderer without that store returns empty. This resolves a target;
     * Core still authorizes the stamped semantic input and the host supplies connection authority.
     */
    public fun resolveChat(
        player: Player,
        generation: Long,
        token: String,
    ): Optional<TargetSnapshot.Target>
}
