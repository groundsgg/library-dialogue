package gg.grounds.dialogue.minestom

import java.time.Duration
import net.kyori.adventure.key.Key

/** A non-looping resource-pack recording; duration must match the complete unchanged clip. */
@JvmRecord
public data class MinestomDialogueRecording(val soundKey: String, val duration: Duration) {
    init {
        Key.key(soundKey)
        require(!duration.isNegative && !duration.isZero && duration <= Duration.ofSeconds(60)) {
            "Invalid recording duration"
        }
    }
}
