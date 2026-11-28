package gg.grounds.dialogue.testkit

import gg.grounds.dialogue.core.runtime.PresentationPreferences
import gg.grounds.dialogue.presentation.DialogueSurface
import gg.grounds.dialogue.presentation.WidgetFrame
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Thread-safe observation of the shared presentation surface port. */
public class RecordingDialogueSurface : DialogueSurface {
    public class SurfaceSnapshot(
        /** Session identity associated with this recording, or null when absent. */
        @get:JvmName("sessionId") public val sessionId: UUID?,
        /** Audience identity associated with this recording, or null when absent. */
        @get:JvmName("audienceId") public val audienceId: String?,
        /** Host-supplied connection generation associated with this recording. */
        @get:JvmName("hostGeneration") public val hostGeneration: Long,
        /** Surface key associated with this recording, or null when absent. */
        @get:JvmName("surfaceKey") public val surfaceKey: String?,
        /** Surface generation associated with this recording. */
        @get:JvmName("generation") public val generation: Long,
        frames: List<WidgetFrame>,
        configurations: List<PresentationPreferences>,
        /** Whether the recording was closed at snapshot time. */
        @get:JvmName("closed") public val closed: Boolean,
        /** Number of close calls observed at snapshot time. */
        @get:JvmName("closeCalls") public val closeCalls: Int,
        /** Number of writes or configurations rejected after closure at snapshot time. */
        @get:JvmName("rejectedWrites") public val rejectedWrites: Int,
    ) {
        /** Unmodifiable snapshot of recorded widget frames. */
        @get:JvmName("frames") public val frames: List<WidgetFrame> = java.util.List.copyOf(frames)
        /** Unmodifiable snapshot of recorded presentation configurations. */
        @get:JvmName("configurations")
        public val configurations: List<PresentationPreferences> =
            java.util.List.copyOf(configurations)

        override fun equals(other: Any?): Boolean =
            other is SurfaceSnapshot &&
                sessionId == other.sessionId &&
                audienceId == other.audienceId &&
                hostGeneration == other.hostGeneration &&
                surfaceKey == other.surfaceKey &&
                generation == other.generation &&
                frames == other.frames &&
                configurations == other.configurations &&
                closed == other.closed &&
                closeCalls == other.closeCalls &&
                rejectedWrites == other.rejectedWrites

        override fun hashCode(): Int {
            var hash = (sessionId?.hashCode() ?: 0)
            hash = 31 * hash + (audienceId?.hashCode() ?: 0)
            hash = 31 * hash + hostGeneration.hashCode()
            hash = 31 * hash + (surfaceKey?.hashCode() ?: 0)
            hash = 31 * hash + generation.hashCode()
            hash = 31 * hash + frames.hashCode()
            hash = 31 * hash + configurations.hashCode()
            hash = 31 * hash + closed.hashCode()
            hash = 31 * hash + closeCalls.hashCode()
            hash = 31 * hash + rejectedWrites.hashCode()
            return hash
        }

        override fun toString(): String =
            "SurfaceSnapshot[sessionId=$sessionId, audienceId=$audienceId, hostGeneration=$hostGeneration, surfaceKey=$surfaceKey, generation=$generation, frames=$frames, configurations=$configurations, closed=$closed, closeCalls=$closeCalls, rejectedWrites=$rejectedWrites]"
    }

    private val entries = ArrayList<Entry>()

    private class Entry(
        val sessionId: UUID?,
        val audienceId: String?,
        val hostGeneration: Long,
        val surfaceKey: String?,
        val generation: Long,
        val state: RecordingState<WidgetFrame>,
    )

    /**
     * Creates a new synchronized surface recording with initial preferences and an immediately
     * completed handle. Frame/configuration writes are recorded without native output. Close is
     * idempotent in effect, all close calls are counted and later writes fail/count as rejected.
     * This test double does not enforce context cancellation or deadlines.
     */
    @Synchronized
    override fun open(
        request: DialogueSurface.SurfaceContext
    ): CompletionStage<DialogueSurface.SurfaceHandle> {
        val state = RecordingState<WidgetFrame>()
        state.configure(request.preferences)
        entries.add(
            Entry(
                request.sessionId,
                request.audienceId,
                request.hostGeneration,
                request.surfaceKey,
                request.generation,
                state,
            )
        )
        return CompletableFuture.completedFuture(
            object : DialogueSurface.SurfaceHandle {
                override fun replace(frame: WidgetFrame): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueSurface) { state.write(frame) }

                override fun configure(
                    preferences: PresentationPreferences
                ): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueSurface) { state.configure(preferences) }

                override fun closeAsync(): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueSurface) { state.close() }
            }
        )
    }

    /**
     * Returns a new unmodifiable list of copied surface recordings under the recorder monitor. This
     * is observation of current recorder state; retained frame/configuration lists remain stable.
     */
    @Synchronized
    public fun snapshots(): List<SurfaceSnapshot> =
        entries
            .stream()
            .map { entry ->
                SurfaceSnapshot(
                    entry.sessionId,
                    entry.audienceId,
                    entry.hostGeneration,
                    entry.surfaceKey,
                    entry.generation,
                    entry.state.frames,
                    entry.state.configurations,
                    entry.state.closed,
                    entry.state.closeCalls,
                    entry.state.rejectedWrites,
                )
            }
            .toList()
}
