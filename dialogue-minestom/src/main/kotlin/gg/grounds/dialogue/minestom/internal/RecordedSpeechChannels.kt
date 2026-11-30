package gg.grounds.dialogue.minestom.internal

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import net.minestom.server.network.player.PlayerConnection

/** Shared physical VOICE-key ownership, independent of host/session/listener instances. */
internal object RecordedSpeechChannels {
    private class ConnectionKey(
        connection: PlayerConnection,
        queue: ReferenceQueue<PlayerConnection>?,
    ) : WeakReference<PlayerConnection>(connection, queue) {
        private val hash = System.identityHashCode(connection)

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean =
            this === other || (other is ConnectionKey && get()?.let { it === other.get() } == true)
    }

    private val lock = Any()
    private val expired = ReferenceQueue<PlayerConnection>()
    private val channels = HashMap<ConnectionKey, WeakReference<RecordedSpeechChannel>>()

    fun forConnection(connection: PlayerConnection): RecordedSpeechChannel =
        synchronized(lock) {
            while (true) {
                val key = expired.poll() ?: break
                if (key is ConnectionKey) channels.remove(key)
            }
            val key = ConnectionKey(connection, null)
            channels[key]?.get()
                ?: RecordedSpeechChannel().also {
                    channels[ConnectionKey(connection, expired)] = WeakReference(it)
                }
        }
}

/** Serialized wire actions with no host or transport calls under the queue monitor. */
internal class RecordedSpeechChannel {
    private val lock = Any()
    private val queue = ArrayDeque<() -> Unit>()
    private var draining = false
    private val owners = HashMap<String, Lease>() // Accessed only by the serial drain.

    inner class Lease(
        val key: String,
        val current: () -> Boolean,
        val playPacket: () -> Boolean,
        val stopPacket: () -> Unit,
        val revoked: () -> Unit,
    ) : RecordedSpeechTransport {
        override fun start(published: Runnable) = dispatch {
            if (!current()) return@dispatch
            val previous = owners.put(key, this)
            if (previous != null && previous !== this) {
                safely { previous.revoked() }
                safely { previous.stopPacket() }
            }
            if (!current()) {
                if (owners[key] === this) owners.remove(key)
                return@dispatch
            }
            try {
                if (playPacket()) published.run()
                else {
                    if (owners[key] === this) owners.remove(key)
                    safely { revoked() }
                }
            } catch (_: Exception) {
                if (owners[key] === this) {
                    owners.remove(key)
                    safely { stopPacket() }
                }
                safely { revoked() }
            }
        }

        override fun stop() = dispatch {
            if (owners[key] === this) {
                owners.remove(key)
                safely { stopPacket() }
            }
        }

        override fun finish() = dispatch { if (owners[key] === this) owners.remove(key) }
    }

    private inline fun safely(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {}
    }

    private fun dispatch(action: () -> Unit) {
        val run =
            synchronized(lock) {
                queue.addLast(action)
                if (draining) false
                else {
                    draining = true
                    true
                }
            }
        if (!run) return
        while (true) {
            val next =
                synchronized(lock) {
                    queue.pollFirst().also { if (it == null) draining = false }
                } ?: return
            try {
                next()
            } catch (failure: Throwable) {
                synchronized(lock) { draining = false }
                throw failure
            }
        }
    }
}
