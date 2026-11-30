package gg.grounds.dialogue.minestom

import gg.grounds.dialogue.core.validation.ContentPin
import gg.grounds.dialogue.minestom.internal.RecordedSpeechChannels
import gg.grounds.dialogue.minestom.internal.RecordedSpeechCue
import gg.grounds.dialogue.minestom.internal.RecordedSpeechPlayback
import gg.grounds.dialogue.minestom.internal.RecordedSpeechVisit
import java.util.function.BooleanSupplier
import java.util.function.Function
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.sound.SoundStop
import net.minestom.server.coordinate.Pos
import net.minestom.server.entity.Player
import net.minestom.server.instance.Instance
import net.minestom.server.timer.TaskSchedule

/**
 * Optional fixed recording playback for one conversation and one concrete player connection. Supply
 * it as the request's speechListener. The host resolves content to recordings (null means silent)
 * and supplies its current-lifetime predicate. Callbacks run on the player instance scheduler. Only
 * acknowledged current NPC messages are supplied by the host. Playback uses the borrowed speaker's
 * valid look origin, VOICE source, volume 0.8 and unchanged pitch 1.
 *
 * Natural typewriter and clip completion do not truncate sound. Accepted manual reveal and other
 * typed message interruptions stop only the owned visit. A listener cannot be reused for another
 * conversation. Close it with the host's session lifetime; the shared NPC is never owned here.
 */
@JvmSuppressWildcards
public class MinestomDialogueRecordedSpeech(
    private val player: Player,
    private val instance: Instance,
    private val contentPin: ContentPin,
    private val valid: BooleanSupplier,
    private val recordings: Function<MinestomDialogueMessageEvent, MinestomDialogueRecording?>,
) : MinestomDialogueMessageListener, AutoCloseable {
    private val connection = player.playerConnection

    private fun sameConnection(): Boolean =
        player.playerConnection === connection && player.isOnline

    private fun current(): Boolean =
        try {
            sameConnection() && player.instance === instance && valid.asBoolean
        } catch (_: Exception) {
            false
        }

    private val channel = RecordedSpeechChannels.forConnection(connection)
    private val output: RecordedSpeechPlayback =
        RecordedSpeechPlayback(
            ::current,
            { selection, cue ->
                val key = Key.key(cue.recording.soundKey)
                channel.Lease(
                    key.asString(),
                    { output.isActive(selection) && current() && output.isActive(selection) },
                    {
                        val anchor = cue.speaker?.snapshot?.get()
                        if (
                            !sameConnection() ||
                                player.instance !== instance ||
                                anchor?.valid == false
                        )
                            false
                        else {
                            val position = anchor?.lookOrigin ?: cue.position
                            player.playSound(
                                Sound.sound(key, Sound.Source.VOICE, .8f, 1f),
                                position.x(),
                                position.y(),
                                position.z(),
                            )
                            true
                        }
                    },
                    {
                        if (sameConnection())
                            player.stopSound(SoundStop.namedOnSource(key, Sound.Source.VOICE))
                    },
                    { output.cancel(selection) },
                )
            },
            { delay, task ->
                val scheduled =
                    player
                        .scheduler()
                        .buildTask(task)
                        .delay(TaskSchedule.duration(delay))
                        .schedule()
                AutoCloseable { scheduled.cancel() }
            },
        )

    private fun visit(event: MinestomDialogueMessageEvent) =
        RecordedSpeechVisit(event.view.sessionId, event.view.nodeVisitId, event.view.nodeId)

    override fun onMessagePresented(event: MinestomDialogueMessageEvent) {
        if (
            event.view.contentPin != contentPin ||
                event.speaker.instance !== instance ||
                !sameConnection() ||
                player.instance !== instance
        )
            return
        val selection = output.reserve(visit(event)) ?: return
        try {
            if (!current() || !output.isPending(selection)) {
                output.abandon(selection)
                return
            }
            val recording = recordings.apply(event)
            if (recording == null || !output.isPending(selection)) {
                output.abandon(selection)
                return
            }
            val anchor = event.speaker.snapshot.get()
            if (!anchor.valid) {
                output.abandon(selection)
                return
            }
            val position = anchor.lookOrigin
            output.commit(
                selection,
                RecordedSpeechCue(
                    recording,
                    Pos(position.x(), position.y(), position.z()),
                    event.speaker,
                ),
            )
        } catch (_: Exception) {
            output.abandon(selection)
        }
    }

    override fun onMessageInterrupted(event: MinestomDialogueMessageInterruption) {
        if (event.message.view.contentPin == contentPin) output.stop(visit(event.message))
    }

    // Legacy callbacks describe typewriter effects, not recording lifetime.
    override fun onRevealed(event: MinestomDialogueSpeechEvent): Unit = Unit

    override fun onStop(reason: MinestomDialogueSpeechListener.StopReason): Unit = Unit

    /** Stops this listener's current recording without allowing the same visit to replay. */
    public fun stopCurrent(): Unit = output.stopCurrent()

    override fun close(): Unit = output.close()
}
