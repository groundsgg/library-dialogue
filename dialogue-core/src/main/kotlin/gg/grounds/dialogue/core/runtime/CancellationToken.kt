package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.port.OwnedResource
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/** Host-owned cancellation signal, valid before a runtime handle exists. */
public class CancellationToken {
    private val id = UUID.randomUUID()
    private val reason = AtomicReference<DialogueEndReason>()
    private val listeners = ConcurrentHashMap.newKeySet<Listener>()

    private class Listener(private val callback: Consumer<DialogueEndReason>) {
        private val fired = AtomicBoolean()

        fun fire(reason: DialogueEndReason) {
            if (fired.compareAndSet(false, true)) callback.accept(reason)
        }
    }

    /**
     * Returns this token's stable randomly assigned identity, used in duplicate-start identity
     * checks.
     */
    public fun id(): UUID = id

    /**
     * Returns whether a first cancellation reason has been recorded; listeners may still be
     * running.
     */
    public fun isCancelled(): Boolean = reason.get() != null

    /** Returns the first recorded cancellation reason, or null before cancellation. */
    public fun reason(): DialogueEndReason? = reason.get()

    /**
     * Registers a callback fired at most once, either by the cancelling thread or inline here when
     * already cancelled. Registration and cancellation may race; callbacks have no scheduler
     * affinity. Closing the returned registration removes it but cannot retract a callback already
     * selected. An inline callback exception escapes this call; the token and callback remain
     * host-owned.
     */
    public fun onCancel(callback: Consumer<DialogueEndReason>): OwnedResource {
        val listener = Listener(callback)
        listeners.add(listener)
        reason.get()?.let {
            listeners.remove(listener)
            listener.fire(it)
        }
        return OwnedResource {
            listeners.remove(listener)
            CompletableFuture.completedFuture(null)
        }
    }

    /**
     * Records the first reason and synchronously notifies listeners; subsequent calls do nothing.
     * RuntimeExceptions from listeners are accumulated while remaining listeners are visited, then
     * re-thrown with later failures suppressed. A concurrent registration may run on its own
     * thread.
     */
    public fun cancel(reason: DialogueEndReason) {
        if (!this.reason.compareAndSet(null, reason)) return
        var failure: RuntimeException? = null
        for (listener in listeners) {
            try {
                listener.fire(reason)
            } catch (cause: RuntimeException) {
                if (failure == null) failure = cause else failure.addSuppressed(cause)
            }
        }
        listeners.clear()
        failure?.let { throw it }
    }
}
