package gg.grounds.dialogue.minestom.internal

import gg.grounds.dialogue.minestom.MinestomDialogueRecording
import java.time.Duration
import java.util.UUID
import net.minestom.server.coordinate.Point

internal data class RecordedSpeechVisit(
    val session: UUID,
    val nodeVisitId: Long,
    val nodeId: String,
)

internal data class RecordedSpeechCue(val recording: MinestomDialogueRecording, val position: Point)

/** One viewer's fixed recording; timer callbacks cannot affect a different message visit. */
internal class RecordedSpeechPlayback(
    private val valid: () -> Boolean,
    private val play: (RecordedSpeechCue) -> Unit,
    private val silence: (String) -> Unit,
    private val schedule: (Duration, Runnable) -> AutoCloseable,
) : AutoCloseable {
    private val lock = Any()
    private var closed = false
    private var generation = 0L
    private var seen: RecordedSpeechVisit? = null
    private var active: Pair<RecordedSpeechVisit, RecordedSpeechCue>? = null
    private var pending: AutoCloseable? = null

    val isSpeaking: Boolean
        get() = synchronized(lock) { active != null }

    fun start(visit: RecordedSpeechVisit, utterance: RecordedSpeechCue) =
        synchronized(lock) {
            if (closed || !valid() || seen == visit) return@synchronized
            if (
                seen != null &&
                    (seen!!.session != visit.session || visit.nodeVisitId < seen!!.nodeVisitId)
            )
                return@synchronized
            halt()
            seen = visit
            active = visit to utterance
            val expected = generation
            try {
                play(utterance)
                val timer =
                    schedule(
                        utterance.recording.duration,
                        Runnable {
                            synchronized(lock) {
                                if (generation == expected && active?.first == visit) {
                                    // The non-looping client sound ends naturally; do not truncate
                                    // its tail.
                                    active = null
                                    pending = null
                                }
                            }
                        },
                    )
                if (active == null || generation != expected) timer.close() else pending = timer
            } catch (_: RuntimeException) {
                halt()
            }
        }

    fun stop(visit: RecordedSpeechVisit) = synchronized(lock) { if (active?.first == visit) halt() }

    fun stopCurrent() = synchronized(lock) { halt() }

    private fun halt() {
        generation++
        val timer = pending
        pending = null
        try {
            timer?.close()
        } catch (_: RuntimeException) {}
        val sound = active
        active = null
        if (sound != null) {
            try {
                silence(sound.second.recording.soundKey)
            } catch (_: RuntimeException) {}
        }
    }

    override fun close() =
        synchronized(lock) {
            if (!closed) {
                closed = true
                halt()
            }
        }
}
