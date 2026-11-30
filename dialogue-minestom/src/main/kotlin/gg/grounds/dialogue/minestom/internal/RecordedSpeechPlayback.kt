package gg.grounds.dialogue.minestom.internal

import gg.grounds.dialogue.minestom.MinestomDialogueRecording
import gg.grounds.dialogue.minestom.MinestomSpeakerBinding
import java.time.Duration
import java.util.UUID
import net.minestom.server.coordinate.Point

internal data class RecordedSpeechVisit(
    val session: UUID,
    val nodeVisitId: Long,
    val nodeId: String,
)

internal data class RecordedSpeechCue(
    val recording: MinestomDialogueRecording,
    val position: Point,
    val speaker: MinestomSpeakerBinding? = null,
)

internal interface RecordedSpeechTransport {
    fun start(published: Runnable)

    fun stop()

    fun finish()
}

/** State transitions only under the monitor; all application/transport callbacks run outside it. */
internal class RecordedSpeechPlayback(
    private val valid: () -> Boolean,
    private val transport: (Selection, RecordedSpeechCue) -> RecordedSpeechTransport,
    private val schedule: (Duration, Runnable) -> AutoCloseable,
) : AutoCloseable {
    class Selection internal constructor(val visit: RecordedSpeechVisit)

    private class Active(val selection: Selection, val cue: RecordedSpeechCue) {
        var transport: RecordedSpeechTransport? = null
        var timer: AutoCloseable? = null
    }

    private val lock = Any()
    private var closed = false
    private var seen: RecordedSpeechVisit? = null
    private var pending: Selection? = null
    private var active: Active? = null

    val isSpeaking: Boolean
        get() = synchronized(lock) { active != null }

    fun isActive(selection: Selection): Boolean =
        synchronized(lock) { !closed && active?.selection === selection }

    fun isPending(selection: Selection): Boolean =
        synchronized(lock) { !closed && pending === selection }

    /** Claims even silent/failed visits before calling host code. */
    fun reserve(visit: RecordedSpeechVisit): Selection? {
        val selected: Selection
        val previous: Active?
        synchronized(lock) {
            val last = seen
            if (
                closed ||
                    (last != null &&
                        (last.session != visit.session || visit.nodeVisitId <= last.nodeVisitId))
            )
                return null
            seen = visit
            selected = Selection(visit)
            pending = selected
            previous = active
            active = null
        }
        retire(previous, false)
        return selected.takeIf(::isPending)
    }

    fun abandon(selection: Selection) {
        synchronized(lock) { if (pending === selection) pending = null }
    }

    fun commit(selection: Selection, cue: RecordedSpeechCue) {
        if (!isPending(selection)) return
        val allowed =
            try {
                valid()
            } catch (_: Exception) {
                false
            }
        if (!allowed) {
            abandon(selection)
            return
        }
        val playing =
            synchronized(lock) {
                if (closed || pending !== selection) return
                pending = null
                Active(selection, cue).also { active = it }
            }
        try {
            val output = transport(selection, cue)
            val attached =
                synchronized(lock) {
                    if (active !== playing) false
                    else {
                        playing.transport = output
                        true
                    }
                }
            if (!attached) {
                safely { output.stop() }
                return
            }
            output.start(Runnable { published(playing) })
        } catch (_: Exception) {
            cancel(selection)
        }
    }

    private fun published(playing: Active) {
        if (!isActive(playing.selection)) return
        try {
            val timer = schedule(playing.cue.recording.duration, Runnable { completed(playing) })
            val attached =
                synchronized(lock) {
                    if (active !== playing) false
                    else {
                        playing.timer = timer
                        true
                    }
                }
            if (!attached) safely { timer.close() }
        } catch (_: Exception) {
            cancel(playing.selection)
        }
    }

    private fun completed(playing: Active) {
        val finished =
            synchronized(lock) {
                if (active !== playing) false
                else {
                    active = null
                    true
                }
            }
        if (finished) retire(playing, true)
    }

    fun cancel(selection: Selection) {
        val previous =
            synchronized(lock) {
                if (pending === selection) pending = null
                if (active?.selection !== selection) null else active.also { active = null }
            }
        retire(previous, false)
    }

    fun stop(visit: RecordedSpeechVisit) {
        val previous =
            synchronized(lock) {
                if (pending?.visit == visit) pending = null
                if (active?.selection?.visit != visit) null else active.also { active = null }
            }
        retire(previous, false)
    }

    fun stopCurrent() {
        val previous =
            synchronized(lock) {
                pending = null
                active.also { active = null }
            }
        retire(previous, false)
    }

    private fun retire(previous: Active?, natural: Boolean) {
        if (previous == null) return
        safely { previous.timer?.close() }
        safely { if (natural) previous.transport?.finish() else previous.transport?.stop() }
    }

    private inline fun safely(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {}
    }

    override fun close() {
        val previous =
            synchronized(lock) {
                if (closed) return
                closed = true
                pending = null
                active.also { active = null }
            }
        retire(previous, false)
    }
}
