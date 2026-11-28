package gg.grounds.dialogue.testkit

import gg.grounds.dialogue.core.port.DialogueRenderer
import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.runtime.PresentationPreferences
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/** Thread-safe observation of the public core renderer port. */
public class RecordingDialogueRenderer : DialogueRenderer {
    public class PresentationSnapshot(
        /** Session identity associated with this recording, or null when absent. */
        @get:JvmName("sessionId") public val sessionId: UUID?,
        /** Audience identity associated with this recording, or null when absent. */
        @get:JvmName("audienceId") public val audienceId: String?,
        /** Host-supplied connection generation associated with this recording. */
        @get:JvmName("hostGeneration") public val hostGeneration: Long,
        views: List<DialogueView>,
        configurations: List<PresentationPreferences>,
        /** Whether the recording was closed at snapshot time. */
        @get:JvmName("closed") public val closed: Boolean,
        /** Number of close calls observed at snapshot time. */
        @get:JvmName("closeCalls") public val closeCalls: Int,
        /** Number of writes or configurations rejected after closure at snapshot time. */
        @get:JvmName("rejectedWrites") public val rejectedWrites: Int,
    ) {
        /** Unmodifiable snapshot of recorded semantic writes. */
        @get:JvmName("views") public val views: List<DialogueView> = java.util.List.copyOf(views)
        /** Unmodifiable snapshot of recorded presentation configurations. */
        @get:JvmName("configurations")
        public val configurations: List<PresentationPreferences> =
            java.util.List.copyOf(configurations)

        override fun equals(other: Any?): Boolean =
            other is PresentationSnapshot &&
                sessionId == other.sessionId &&
                audienceId == other.audienceId &&
                hostGeneration == other.hostGeneration &&
                views == other.views &&
                configurations == other.configurations &&
                closed == other.closed &&
                closeCalls == other.closeCalls &&
                rejectedWrites == other.rejectedWrites

        override fun hashCode(): Int {
            var hash = (sessionId?.hashCode() ?: 0)
            hash = 31 * hash + (audienceId?.hashCode() ?: 0)
            hash = 31 * hash + hostGeneration.hashCode()
            hash = 31 * hash + views.hashCode()
            hash = 31 * hash + configurations.hashCode()
            hash = 31 * hash + closed.hashCode()
            hash = 31 * hash + closeCalls.hashCode()
            hash = 31 * hash + rejectedWrites.hashCode()
            return hash
        }

        override fun toString(): String =
            "PresentationSnapshot[sessionId=$sessionId, audienceId=$audienceId, hostGeneration=$hostGeneration, views=$views, configurations=$configurations, closed=$closed, closeCalls=$closeCalls, rejectedWrites=$rejectedWrites]"
    }

    private val entries = ArrayList<Entry>()

    private class Entry(
        val sessionId: UUID?,
        val audienceId: String?,
        val hostGeneration: Long,
        val state: RecordingState<DialogueView>,
    )

    /**
     * Creates a new synchronized recording with the request's initial preferences and returns an
     * immediately completed handle. Replacements/configurations record values without native
     * output; close is idempotent in effect and every call is counted. Writes after close fail and
     * are counted. This test double does not enforce request cancellation/deadlines or perform
     * gameplay effects.
     */
    @Synchronized
    override fun prepare(
        request: DialogueRenderer.PresentationRequest
    ): CompletionStage<DialogueRenderer.PresentationHandle> {
        val state = RecordingState<DialogueView>()
        state.configure(request.preferences)
        entries.add(
            Entry(
                request.sessionId,
                request.audienceId,
                request.hostGeneration,
                state,
            )
        )
        return CompletableFuture.completedFuture(
            object : DialogueRenderer.PresentationHandle {
                override fun replace(frame: DialogueView): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueRenderer) { state.write(frame) }

                override fun reconfigure(
                    preferences: PresentationPreferences
                ): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueRenderer) { state.configure(preferences) }

                override fun closeAsync(): CompletionStage<Void> =
                    synchronized(this@RecordingDialogueRenderer) { state.close() }
            }
        )
    }

    /**
     * Returns a new unmodifiable list of copied recording snapshots under the recorder monitor.
     * Retained views/configuration lists do not change with later writes; new calls observe live
     * state.
     */
    @Synchronized
    public fun snapshots(): List<PresentationSnapshot> =
        entries
            .stream()
            .map { entry ->
                PresentationSnapshot(
                    entry.sessionId,
                    entry.audienceId,
                    entry.hostGeneration,
                    entry.state.frames,
                    entry.state.configurations,
                    entry.state.closed,
                    entry.state.closeCalls,
                    entry.state.rejectedWrites,
                )
            }
            .toList()
}
