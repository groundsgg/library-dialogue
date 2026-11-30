package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.validation.ContentPin
import java.io.IOException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import net.minestom.server.coordinate.Pos
import net.minestom.server.network.packet.server.play.SoundEffectPacket
import net.minestom.server.network.packet.server.play.StopSoundPacket
import net.minestom.testing.Env
import net.minestom.testing.EnvTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

@EnvTest
class RecordedSpeechReviewTest {
    private class Fixture(val env: Env) {
        val instance = env.createFlatInstance()
        val connection = env.createConnection()
        val player = connection.connect(instance, Pos(0.0, 42.0, 0.0))
        val pin = ContentPin("0".repeat(64))
        val recording = MinestomDialogueRecording("demo:shared", Duration.ofSeconds(3))
        var origin = Pos(0.0, 43.0, 0.0)
        var anchorValid = true
        val speaker =
            MinestomSpeakerBinding("speaker", instance) {
                MinestomSpeakerBinding.AnchorSnapshot(Pos.ZERO, 0f, origin, anchorValid)
            }

        fun event(visit: Long = 1, session: UUID = UUID(0, 1)) =
            MinestomDialogueMessageEvent(
                DialogueView(
                    session,
                    pin,
                    "message",
                    visit,
                    DialogueView.State.REVEALING,
                    1,
                    1,
                    "en",
                    "Speaker",
                    "Hello",
                    emptyList(),
                    null,
                    5,
                    0,
                    DialogueView.HintPhase.REVEAL,
                    "",
                    null,
                ),
                "speaker",
                speaker,
            )

        fun listener(
            valid: () -> Boolean = { true },
            resolver: (MinestomDialogueMessageEvent) -> MinestomDialogueRecording? = { recording },
        ) = MinestomDialogueRecordedSpeech(player, instance, pin, valid, resolver)
    }

    @Test
    fun stopsDuringResolutionCancelPendingPublication(env: Env) {
        for (typed in listOf(false, true)) {
            val f = Fixture(env)
            val sounds = f.connection.trackIncoming(SoundEffectPacket::class.java)
            lateinit var listener: MinestomDialogueRecordedSpeech
            listener = f.listener { event ->
                if (typed)
                    listener.onMessageInterrupted(
                        MinestomDialogueMessageInterruption(
                            event,
                            MinestomDialogueMessageInterruption.Reason.MANUAL_REVEAL,
                        )
                    )
                else listener.stopCurrent()
                f.recording
            }
            listener.onMessagePresented(f.event())
            env.tick()
            assertTrue(
                sounds.collect().isEmpty(),
                "A resolver cannot start after its visit was stopped",
            )
            listener.close()
        }
    }

    @Test
    fun speakerAnchorIsReadAfterResolution(env: Env) {
        val f = Fixture(env)
        val sounds = f.connection.trackIncoming(SoundEffectPacket::class.java)
        val listener = f.listener {
            f.origin = Pos(5.0, 45.0, 6.0)
            f.recording
        }
        listener.onMessagePresented(f.event())
        env.tick()
        val origin = sounds.collect().single().origin()
        assertEquals(5.0, origin.x())
        assertEquals(45.0, origin.y())
        assertEquals(6.0, origin.z())
        listener.close()
    }

    @Test
    fun invalidatedAnchorAndSilentNewVisitFenceLateOlderPresentation(env: Env) {
        val f = Fixture(env)
        var invalidate = true
        val sounds = f.connection.trackIncoming(SoundEffectPacket::class.java)
        val listener = f.listener { event ->
            if (invalidate) {
                f.anchorValid = false
                f.recording
            } else if (event.view.nodeVisitId == 2L) null else f.recording
        }
        listener.onMessagePresented(f.event())
        f.anchorValid = true
        invalidate = false
        listener.onMessagePresented(f.event(2))
        listener.onMessagePresented(f.event(1))
        env.tick()
        assertTrue(sounds.collect().isEmpty())
        listener.close()
    }

    @Test
    fun olderListenerCannotStopNewOwnerOfSameConnectionAndKey(env: Env) {
        val f = Fixture(env)
        val first = f.listener()
        val second = f.listener()
        first.onMessagePresented(f.event(session = UUID(0, 1)))
        second.onMessagePresented(f.event(session = UUID(0, 2)))
        env.tick()
        val lateStops = f.connection.trackIncoming(StopSoundPacket::class.java)
        first.close()
        env.tick()
        assertTrue(lateStops.collect().isEmpty(), "Retired owner must not stop the newer recording")
        val currentStops = f.connection.trackIncoming(StopSoundPacket::class.java)
        second.close()
        env.tick()
        assertEquals(1, currentStops.collect().size)
    }

    @Test
    fun sameKeyOnDifferentConnectionsHasIndependentOwnership(env: Env) {
        val one = Fixture(env)
        val two = Fixture(env)
        val first = one.listener()
        val second = two.listener()
        first.onMessagePresented(one.event())
        second.onMessagePresented(two.event())
        env.tick()
        val stops = two.connection.trackIncoming(StopSoundPacket::class.java)
        first.close()
        env.tick()
        assertTrue(stops.collect().isEmpty())
        val owned = two.connection.trackIncoming(StopSoundPacket::class.java)
        second.close()
        env.tick()
        assertEquals(1, owned.collect().size)
    }

    @Test
    fun ordinaryLookupExceptionDoesNotDisableFollowingVisits(env: Env) {
        val f = Fixture(env)
        val sounds = f.connection.trackIncoming(SoundEffectPacket::class.java)
        val listener = f.listener { event ->
            if (event.view.nodeVisitId == 1L) throw IOException("Recording unavailable")
            else f.recording
        }
        assertDoesNotThrow { listener.onMessagePresented(f.event()) }
        listener.onMessagePresented(f.event(2))
        env.tick()
        assertEquals(1, sounds.collect().size)
        listener.close()
    }

    @Test
    fun applicationPredicateCannotHoldThePlaybackMonitorDuringDisconnect(env: Env) {
        val f = Fixture(env)
        val hostLock = Any()
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        val listener =
            f.listener(
                valid = {
                    if (calls.incrementAndGet() > 1) {
                        entered.countDown()
                        synchronized(hostLock) { true }
                    } else true
                }
            )
        var starting: CompletableFuture<Void>? = null
        var closing: CompletableFuture<Void>? = null
        try {
            synchronized(hostLock) {
                starting = CompletableFuture.runAsync { listener.onMessagePresented(f.event()) }
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                closing = CompletableFuture.runAsync { listener.close() }
                closing!!.get(3, TimeUnit.SECONDS)
            }
        } finally {
            starting?.get(3, TimeUnit.SECONDS)
            closing?.get(3, TimeUnit.SECONDS)
            listener.close()
        }
    }
}
