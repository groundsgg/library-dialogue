package gg.grounds.dialogue.minestom.internal

import gg.grounds.dialogue.minestom.MinestomDialogueRecording
import java.time.Duration
import java.util.UUID
import net.minestom.server.coordinate.Pos
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RecordedSpeechPlaybackTest {
    private class Fixture {
        var valid = true
        val played = mutableListOf<String>()
        val stopped = mutableListOf<String>()
        val scheduled = mutableListOf<Runnable>()
        val output =
            RecordedSpeechPlayback(
                { valid },
                { _, cue ->
                    object : RecordedSpeechTransport {
                        override fun start(published: Runnable) {
                            played.add(cue.recording.soundKey)
                            published.run()
                        }

                        override fun stop() {
                            stopped.add(cue.recording.soundKey)
                        }

                        override fun finish() = Unit
                    }
                },
                { delay, task ->
                    assertEquals(Duration.ofSeconds(3), delay)
                    scheduled.add(task)
                    AutoCloseable {}
                },
            )

        fun start(visit: RecordedSpeechVisit, cue: RecordedSpeechCue) {
            output.reserve(visit)?.let { output.commit(it, cue) }
        }

        fun visit(number: Long) = RecordedSpeechVisit(UUID(0, 1), number, "start")

        val voice =
            RecordedSpeechCue(
                MinestomDialogueRecording("demo:voice/welcome", Duration.ofSeconds(3)),
                Pos.ZERO,
            )
    }

    @Test
    fun `natural completion leaves the same visit unreplayed without truncating sound`() {
        val f = Fixture()
        f.start(f.visit(1), f.voice)
        f.start(f.visit(1), f.voice)
        assertEquals(listOf(f.voice.recording.soundKey), f.played)
        assertTrue(f.stopped.isEmpty())
        f.scheduled.single().run()
        assertFalse(f.output.isSpeaking)
        assertTrue(
            f.stopped.isEmpty(),
            "Natural clip completion must not send an early stop packet",
        )
        f.start(f.visit(1), f.voice)
        assertEquals(1, f.played.size)
    }

    @Test
    fun `late old completion and interruption never stop a new visit using the same sound key`() {
        val f = Fixture()
        f.start(f.visit(1), f.voice)
        val oldCompletion = f.scheduled.single()
        f.start(f.visit(2), f.voice)
        assertEquals(1, f.stopped.size)
        oldCompletion.run()
        f.output.stop(f.visit(1))
        assertTrue(f.output.isSpeaking)
        assertEquals(1, f.stopped.size)
        f.output.stop(f.visit(2))
        assertFalse(f.output.isSpeaking)
        assertEquals(2, f.stopped.size)
        f.start(f.visit(2), f.voice)
        assertEquals(2, f.played.size)
    }

    @Test
    fun `recipient outputs have independent state and an invalid connection cannot start`() {
        val one = Fixture()
        val two = Fixture()
        one.start(one.visit(1), one.voice)
        two.start(two.visit(1), two.voice)
        one.output.close()
        assertTrue(two.output.isSpeaking)
        assertTrue(two.stopped.isEmpty())
        one.start(one.visit(2), one.voice)
        assertEquals(1, one.played.size)
        two.valid = false
        two.start(two.visit(2), two.voice)
        assertEquals(1, two.played.size)
        two.output.close()
        assertEquals(1, two.stopped.size)
    }

    @Test
    fun `late visits and foreign sessions cannot replace the owned conversation`() {
        val f = Fixture()
        f.start(f.visit(2), f.voice)
        f.start(f.visit(1), f.voice)
        f.start(RecordedSpeechVisit(UUID(0, 2), 5, "foreign"), f.voice)
        assertEquals(1, f.played.size)
        assertTrue(f.stopped.isEmpty())
    }

    @Test
    fun `queued publication starts its clock only after the actual packet and canceled acknowledgements stay inert`() {
        var published: Runnable? = null
        var timers = 0
        val output =
            RecordedSpeechPlayback(
                { true },
                { _, _ ->
                    object : RecordedSpeechTransport {
                        override fun start(ack: Runnable) {
                            published = ack
                        }

                        override fun stop() = Unit

                        override fun finish() = Unit
                    }
                },
                { _, _ ->
                    timers++
                    AutoCloseable {}
                },
            )
        val cue =
            RecordedSpeechCue(
                MinestomDialogueRecording("demo:queued", Duration.ofSeconds(3)),
                Pos.ZERO,
            )
        val first = output.reserve(RecordedSpeechVisit(UUID(0, 1), 1, "start"))!!
        output.commit(first, cue)
        assertEquals(0, timers)
        val late = published!!
        output.stopCurrent()
        late.run()
        assertEquals(0, timers)
        val second = output.reserve(RecordedSpeechVisit(UUID(0, 1), 2, "start"))!!
        output.commit(second, cue)
        assertEquals(0, timers)
        published!!.run()
        assertEquals(1, timers)
        output.close()
    }

    @Test
    fun `failed playback cannot leave an owned sound or scheduled lifetime`() {
        var scheduled = false
        val output =
            RecordedSpeechPlayback(
                { true },
                { _, _ ->
                    object : RecordedSpeechTransport {
                        override fun start(published: Runnable) {
                            error("connection expired")
                        }

                        override fun stop() = Unit

                        override fun finish() = Unit
                    }
                },
                { _, _ ->
                    scheduled = true
                    AutoCloseable {}
                },
            )
        val selection = output.reserve(RecordedSpeechVisit(UUID(0, 1), 1, "start"))!!
        output.commit(
            selection,
            RecordedSpeechCue(
                MinestomDialogueRecording("demo:voice/welcome", Duration.ofSeconds(3)),
                Pos.ZERO,
            ),
        )
        assertFalse(output.isSpeaking)
        assertFalse(scheduled)
    }
}
