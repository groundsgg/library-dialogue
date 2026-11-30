package gg.grounds.dialogue.minestom.render

import gg.grounds.dialogue.core.InternalDialogueApi
import gg.grounds.dialogue.core.internal.OwnedScope
import gg.grounds.dialogue.core.internal.SerialCommandQueue
import gg.grounds.dialogue.core.port.OwnedResource
import gg.grounds.dialogue.core.runtime.DialogueFailure
import gg.grounds.dialogue.minestom.geometry.NpcPanelTransform
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import net.kyori.adventure.text.Component
import net.minestom.server.coordinate.Pos
import net.minestom.server.coordinate.Vec
import net.minestom.server.entity.Entity
import net.minestom.server.entity.EntityType
import net.minestom.server.entity.Player
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta
import net.minestom.server.entity.metadata.display.TextDisplayMeta
import net.minestom.server.instance.Instance

/**
 * Paired native displays borrow the owner's queue, resource scope and connection budget. Calls use
 * that queue; spawn completion retains the scope's late-acquisition cleanup. Pair release waits for
 * both preparations, then uses the same queue. The owner bundles writes, marks obsolete slots
 * hidden after both hides, and commits newly painted panel/pose caches after all panel paints. This
 * output owns no lifecycle, frame acknowledgement or cache.
 */
@OptIn(InternalDialogueApi::class)
internal class NpcPanelOutput(
    private val player: Player,
    private val instance: Instance,
    private val displayCount: AtomicInteger,
    private val queue: SerialCommandQueue,
    private val resources: OwnedScope,
    private val spawn: NpcDialogueSurface.SpawnOperation,
) {
    internal inner class Display : OwnedResource {
        val entity: Entity
        private val removed = AtomicBoolean()

        init {
            if (displayCount.incrementAndGet() > 32) {
                displayCount.decrementAndGet()
                throw DialogueFailure("DISPLAY_LIMIT", "NPC connection display budget exceeded")
            }
            entity = Entity(EntityType.TEXT_DISPLAY)
            entity.setAutoViewable(false)
            entity.setNoGravity(true)
            entity.setHasPhysics(false)
            val meta = entity.entityMeta as TextDisplayMeta
            meta.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.FIXED)
            meta.setBrightness(15, 15)
            meta.setLineWidth(32_767)
            meta.setAlignLeft(true)
            meta.setUseDefaultBackground(false)
            meta.setBackgroundColor(0)
            meta.setShadow(false)
            meta.setSeeThrough(false)
            meta.setWidth(12f)
            meta.setHeight(8f)
            meta.setText(Component.empty())
        }

        override fun closeAsync(): CompletionStage<Void> {
            if (removed.compareAndSet(false, true)) {
                entity.removeViewer(player)
                entity.remove()
                displayCount.decrementAndGet()
            }
            return CompletableFuture.completedFuture(null)
        }
    }

    internal inner class Pair(position: Pos) {
        val displays = arrayOfNulls<Display>(2)
        val ready = CompletableFuture<Void>()

        init {
            val spawns =
                displays.indices.map { index ->
                    create(position).thenAccept { displays[index] = it }.toCompletableFuture()
                }
            CompletableFuture.allOf(*spawns.toTypedArray()).whenComplete { _, error ->
                if (error == null) ready.complete(null) else ready.completeExceptionally(error)
            }
        }

        fun release(): CompletionStage<Void> {
            val result = CompletableFuture<Void>()
            ready.whenComplete { _, creationError ->
                queue.execute {
                    val removals =
                        displays.filterNotNull().map {
                            resources.release(it).toCompletableFuture()
                        }
                    CompletableFuture.allOf(*removals.toTypedArray()).whenComplete { _, removalError
                        ->
                        val error = removalError ?: creationError
                        if (error == null) result.complete(null)
                        else result.completeExceptionally(error)
                    }
                }
            }
            return result.minimalCompletionStage()
        }
    }

    fun createPair(position: Pos): Pair = Pair(position)

    private fun create(position: Pos): CompletionStage<Display> = resources.prepare {
        val display = Display()
        val result = CompletableFuture<Display>()
        try {
            spawn.spawn(display.entity, instance, position).whenComplete { _, error ->
                if (error == null) result.complete(display)
                else
                    display.closeAsync().whenComplete { _, cleanupError ->
                        result.completeExceptionally(
                            if (cleanupError == null) error
                            else OwnedResource.PreparationFailure(cleanupError)
                        )
                    }
            }
        } catch (error: Throwable) {
            display.closeAsync()
            result.completeExceptionally(error)
        }
        result
    }

    fun hide(pair: Pair) {
        for (display in pair.displays) {
            checkNotNull(display).entity.editEntityMeta(TextDisplayMeta::class.java) { meta ->
                meta.setText(Component.empty())
                meta.setTransformationInterpolationDuration(0)
            }
        }
    }

    fun paint(
        pair: Pair,
        widget: EncodedFrame.EncodedWidget,
        pose: NpcPanelTransform,
        poseChanged: Boolean,
        contentChanged: Boolean,
    ) = paint(pair, widget, pose, poseChanged, contentChanged, 0.0)

    fun paint(
        pair: Pair,
        widget: EncodedFrame.EncodedWidget,
        pose: NpcPanelTransform,
        poseChanged: Boolean,
        contentChanged: Boolean,
        labelOffset: Double,
    ) {
        val fold = pose.fold
        val nextAngle = fold?.degrees ?: 0.0
        val factor = widget.visualScale
        val scale = 0.32 * factor
        val bounds = widget.bounds
        val angle = if (pose.planeFor(bounds) === pose) 0.0 else Math.toRadians(nextAngle)
        for ((side, entry) in pair.displays.withIndex()) {
            val display = checkNotNull(entry)
            val back = side == 1
            display.entity.editEntityMeta(TextDisplayMeta::class.java) { meta ->
                meta.setText(if (back) widget.back else widget.front)
                meta.setTransformationInterpolationStartDelta(-1)
                meta.setTransformationInterpolationDuration(
                    if (poseChanged || contentChanged) 0
                    else ceil(widget.transition.toMillis() / 50.0).toInt()
                )
                val turn = (if (back) PI else 0.0) - angle
                meta.setLeftRotation(
                    floatArrayOf(
                        0f,
                        sin(turn / 2).toFloat(),
                        0f,
                        cos(turn / 2).toFloat(),
                    )
                )
                meta.setScale(Vec(scale, scale, scale))
                // Native one-line origin uses x = 1 - width / 2 and y = -9 + 7.
                val x =
                    (bounds.x + bounds.width / 2 - 160 + (if (back) factor else -factor)) *
                        NpcPanelTransform.UNIT
                val z = if (back) -0.012 else 0.0
                val hinge = fold?.let { (it.pivot - 160) * NpcPanelTransform.UNIT } ?: 0.0
                val rotatedX =
                    if (angle == 0.0) x else hinge + (x - hinge) * cos(angle) - z * sin(angle)
                val rotatedZ = if (angle == 0.0) z else (x - hinge) * sin(angle) + z * cos(angle)
                val y = translationY(widget, pose)
                meta.setTranslation(Vec(rotatedX, y + labelOffset, rotatedZ))
                meta.setTransformationInterpolationStartDelta(0)
            }
            display.entity.addViewer(player)
        }
    }

    fun translationY(widget: EncodedFrame.EncodedWidget, pose: NpcPanelTransform): Double {
        val factor = widget.visualScale
        val bounds = widget.bounds
        return (pose.speechHeight - bounds.y + bounds.height * (factor - 1) / 2 -
            (2 + widget.paintBaseline) * factor) * NpcPanelTransform.UNIT
    }

    fun translateY(pair: Pair, delta: Double) {
        pair.displays.filterNotNull().forEach { display ->
            display.entity.editEntityMeta(TextDisplayMeta::class.java) { meta ->
                meta.setTransformationInterpolationDuration(1)
                meta.setTransformationInterpolationStartDelta(0)
                meta.setTranslation(meta.translation.add(0.0, delta, 0.0))
            }
        }
    }
}
