package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.validation.ContentPin
import java.time.Duration
import java.util.UUID
import net.minestom.server.coordinate.Pos
import net.minestom.server.network.packet.server.play.SoundEffectPacket
import net.minestom.server.network.packet.server.play.StopSoundPacket
import net.minestom.testing.Env
import net.minestom.testing.EnvTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

@EnvTest
class MinestomDialogueRecordedSpeechTest {
    @Test
    fun recordingsValidateKeyAndDuration() {
        assertEquals(
            Duration.ofSeconds(3),
            MinestomDialogueRecording("demo:voice", Duration.ofSeconds(3)).duration,
        )
        for (duration in listOf(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(61))) {
            assertThrows(IllegalArgumentException::class.java) {
                MinestomDialogueRecording("demo:voice", duration)
            }
        }
        assertThrows(net.kyori.adventure.key.InvalidKeyException::class.java) {
            MinestomDialogueRecording("INVALID KEY", Duration.ofSeconds(1))
        }
    }

    @Test
    fun resourcePackVoiceTransportSupportsCustomKeys(env: Env) {
        val instance = env.createFlatInstance()
        val connection = env.createConnection()
        val player = connection.connect(instance, Pos(0.0, 42.0, 0.0))
        val packets = connection.trackIncoming(SoundEffectPacket::class.java)
        player.playSound(
            net.kyori.adventure.sound.Sound.sound(
                net.kyori.adventure.key.Key.key("demo:custom"),
                net.kyori.adventure.sound.Sound.Source.VOICE,
                .8f,
                1f,
            ),
            2.0,
            43.5,
            3.0,
        )
        env.tick()
        assertEquals(1, packets.collect().size)
    }

    @Test
    fun genericRecordingsArePrivateAnchoredAndIndependentOfTypewriter(env: Env) {
        val instance = env.createFlatInstance()
        val connection = env.createConnection()
        val player = connection.connect(instance, Pos(0.0, 42.0, 0.0))
        val neighbor = env.createConnection()
        neighbor.connect(instance, Pos(1.0, 42.0, 0.0))
        var sounds = connection.trackIncoming(SoundEffectPacket::class.java)
        var stops = connection.trackIncoming(StopSoundPacket::class.java)
        val otherSounds = neighbor.trackIncoming(SoundEffectPacket::class.java)
        val otherStops = neighbor.trackIncoming(StopSoundPacket::class.java)
        val pin = ContentPin("0".repeat(64))
        var anchorValid = true
        var available = true
        var lifetimeValid = true
        var resolverFails = false
        val speaker =
            MinestomSpeakerBinding("speaker", instance) {
                MinestomSpeakerBinding.AnchorSnapshot(
                    Pos(2.0, 42.0, 3.0),
                    0f,
                    Pos(2.0, 43.5, 3.0),
                    anchorValid,
                )
            }
        fun event(
            visit: Long = 1,
            content: ContentPin = pin,
            role: String = "merchant",
            binding: MinestomSpeakerBinding = speaker,
        ) =
            MinestomDialogueMessageEvent(
                DialogueView(
                    UUID(0, 1),
                    content,
                    "offer",
                    visit,
                    DialogueView.State.REVEALING,
                    1,
                    1,
                    "de",
                    "Merchant",
                    "Ein Angebot",
                    emptyList(),
                    null,
                    11,
                    0,
                    DialogueView.HintPhase.REVEAL,
                    "",
                    null,
                ),
                role,
                binding,
            )
        val recording = MinestomDialogueRecording("demo:merchant/offer", Duration.ofSeconds(3))
        val output =
            MinestomDialogueRecordedSpeech(
                player,
                instance,
                pin,
                { lifetimeValid },
                { event ->
                    if (resolverFails) error("Recording lookup unavailable")
                    if (available && event.speakerRole == "merchant") recording else null
                },
            )
        output.onMessagePresented(event(content = ContentPin("1".repeat(64))))
        output.onMessagePresented(event(visit = 1, role = "other"))
        lifetimeValid = false
        output.onMessagePresented(event(visit = 2))
        lifetimeValid = true
        val foreign =
            MinestomSpeakerBinding("foreign", env.createFlatInstance()) {
                MinestomSpeakerBinding.AnchorSnapshot(Pos.ZERO, 0f, Pos.ZERO, true)
            }
        output.onMessagePresented(event(binding = foreign))
        resolverFails = true
        output.onMessagePresented(event(visit = 3))
        resolverFails = false
        anchorValid = false
        output.onMessagePresented(event(visit = 4))
        anchorValid = true
        available = false
        output.onMessagePresented(event(visit = 5))
        env.tick()
        assertTrue(sounds.collect().isEmpty())
        available = true
        sounds = connection.trackIncoming(SoundEffectPacket::class.java)
        assertSame(instance, player.instance, "Test player must have completed its initial spawn")
        assertTrue(player.isOnline, "Test connection must be online")
        val first = event(visit = 6)
        output.onMessagePresented(first)
        output.onMessagePresented(first)
        output.onStop(MinestomDialogueSpeechListener.StopReason.PAUSED)
        env.tick()
        val played = sounds.collect()
        assertEquals(1, played.size)
        assertEquals("demo:merchant/offer", played.single().soundEvent().key().asString())
        assertEquals(2.0, played.single().origin().x())
        assertEquals(43.5, played.single().origin().y())
        assertTrue(stops.collect().isEmpty())
        stops = connection.trackIncoming(StopSoundPacket::class.java)
        lifetimeValid = false
        output.onMessageInterrupted(
            MinestomDialogueMessageInterruption(
                first,
                MinestomDialogueMessageInterruption.Reason.MANUAL_REVEAL,
            )
        )
        env.tick()
        assertEquals(1, stops.collect().size)
        sounds = connection.trackIncoming(SoundEffectPacket::class.java)
        stops = connection.trackIncoming(StopSoundPacket::class.java)
        lifetimeValid = true
        output.onMessagePresented(event(visit = 7))
        env.tick()
        assertEquals(1, sounds.collect().size)
        output.close()
        env.tick()
        assertEquals(1, stops.collect().size)
        assertTrue(otherSounds.collect().isEmpty())
        assertTrue(otherStops.collect().isEmpty())
    }
}
