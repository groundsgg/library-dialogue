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
                { played.add(it.recording.soundKey) },
                { stopped.add(it) },
                { delay, task ->
                    assertEquals(Duration.ofSeconds(3), delay)
                    scheduled.add(task)
                    AutoCloseable {}
                },
            )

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
        f.output.start(f.visit(1), f.voice)
        f.output.start(f.visit(1), f.voice)
        assertEquals(listOf(f.voice.recording.soundKey), f.played)
        assertTrue(f.stopped.isEmpty())
        f.scheduled.single().run()
        assertFalse(f.output.isSpeaking)
        assertTrue(
            f.stopped.isEmpty(),
            "Natural clip completion must not send an early stop packet",
        )
        f.output.start(f.visit(1), f.voice)
        assertEquals(1, f.played.size)
    }

    @Test
    fun `late old completion and interruption never stop a new visit using the same sound key`() {
        val f = Fixture()
        f.output.start(f.visit(1), f.voice)
        val oldCompletion = f.scheduled.single()
        f.output.start(f.visit(2), f.voice)
        assertEquals(1, f.stopped.size)
        oldCompletion.run()
        f.output.stop(f.visit(1))
        assertTrue(f.output.isSpeaking)
        assertEquals(1, f.stopped.size)
        f.output.stop(f.visit(2))
        assertFalse(f.output.isSpeaking)
        assertEquals(2, f.stopped.size)
        f.output.start(f.visit(2), f.voice)
        assertEquals(2, f.played.size)
    }

    @Test
    fun `recipient outputs have independent state and an invalid connection cannot start`() {
        val one = Fixture()
        val two = Fixture()
        one.output.start(one.visit(1), one.voice)
        two.output.start(two.visit(1), two.voice)
        one.output.close()
        assertTrue(two.output.isSpeaking)
        assertTrue(two.stopped.isEmpty())
        one.output.start(one.visit(2), one.voice)
        assertEquals(1, one.played.size)
        two.valid = false
        two.output.start(two.visit(2), two.voice)
        assertEquals(1, two.played.size)
        two.output.close()
        assertEquals(1, two.stopped.size)
    }

    @Test
    fun `late visits and foreign sessions cannot replace the owned conversation`() {
        val f = Fixture()
        f.output.start(f.visit(2), f.voice)
        f.output.start(f.visit(1), f.voice)
        f.output.start(RecordedSpeechVisit(UUID(0, 2), 5, "foreign"), f.voice)
        assertEquals(1, f.played.size)
        assertTrue(f.stopped.isEmpty())
    }

    @Test
    fun `failed playback cannot leave an owned sound or scheduled lifetime`() {
        var scheduled = false
        val output =
            RecordedSpeechPlayback(
                { true },
                { error("connection expired") },
                {},
                { _, _ ->
                    scheduled = true
                    AutoCloseable {}
                },
            )
        output.start(
            RecordedSpeechVisit(UUID(0, 1), 1, "start"),
            RecordedSpeechCue(
                MinestomDialogueRecording("demo:voice/welcome", Duration.ofSeconds(3)),
                Pos.ZERO,
            ),
        )
        assertFalse(output.isSpeaking)
        assertFalse(scheduled)
    }
}
