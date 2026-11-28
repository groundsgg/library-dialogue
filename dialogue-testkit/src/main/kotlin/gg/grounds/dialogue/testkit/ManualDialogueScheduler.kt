package gg.grounds.dialogue.testkit

import gg.grounds.dialogue.core.port.DialogueScheduler
import java.time.Duration
import java.util.PriorityQueue

/** Virtual time. Callbacks run on the sole controller's thread, outside the admission lock. */
public class ManualDialogueScheduler : DialogueScheduler {
    private val lock = Any()
    private val queue = PriorityQueue(compareBy<Job>({ it.at }, { it.sequence }))
    private var now = 0L
    private var sequence = 0L
    private var controlling = false

    private class Job(val at: Long, val sequence: Long, val callback: Runnable) {
        var cancelled = false
    }

    /**
     * Queues a zero-delay callback without executing it inline. Only runUntilIdle/advanceBy drive
     * callbacks, on their sole controller thread; admission can be called from other threads.
     */
    override fun execute(command: Runnable) {
        schedule(Duration.ZERO, command)
    }

    /**
     * Queues a nonnegative virtual delay relative to current time. Overflow and sequence exhaustion
     * throw. The returned cancellation is idempotent; it removes pending work from execution but
     * cannot stop a callback already selected by the controller.
     */
    override fun schedule(delay: Duration, command: Runnable): DialogueScheduler.ScheduledTask =
        synchronized(lock) {
            val deadline = target(delay)
            check(sequence != Long.MAX_VALUE) { "TESTKIT_SEQUENCE_EXHAUSTED" }
            val job = Job(deadline, sequence++, command)
            queue.add(job)
            DialogueScheduler.ScheduledTask {
                synchronized(lock) { job.cancelled = true }
            }
        }

    /**
     * Returns current virtual nanoseconds under the admission lock. Time starts at zero and
     * advances only through the controller; unlike a wrapping system clock, overflow is rejected.
     */
    override fun nanoTime(): Long = synchronized(lock) { now }

    /**
     * Runs callbacks due at current virtual time on the calling controller thread, in deadline then
     * admission order and outside the admission lock. Future jobs remain pending. Reentrant or
     * concurrent control and more than 10000 executed callbacks throw; callback failures propagate
     * while releasing controller ownership.
     */
    public fun runUntilIdle() {
        control(Duration.ZERO)
    }

    /**
     * Visits due deadlines on the calling controller thread, then advances to the requested target.
     * Negative or overflowing durations, concurrent/reentrant control and task-budget exhaustion
     * throw. Callback failures propagate without promising advancement to the target.
     */
    public fun advanceBy(duration: Duration) {
        control(duration)
    }

    private fun target(duration: Duration): Long {
        require(!duration.isNegative) { "Negative duration" }
        return try {
            Math.addExact(now, duration.toNanos())
        } catch (failure: ArithmeticException) {
            throw IllegalArgumentException("Time overflow", failure)
        }
    }

    private fun control(duration: Duration) {
        val end =
            synchronized(lock) {
                check(!controlling) { "TESTKIT_REENTRANT" }
                target(duration).also { controlling = true }
            }
        var count = 0
        try {
            while (true) {
                val next =
                    synchronized(lock) {
                        while (queue.peek()?.cancelled == true) queue.remove()
                        if (queue.isEmpty() || queue.peek().at > end) {
                            now = end
                            return
                        }
                        check(count < 10_000) { "TESTKIT_TASK_BUDGET" }
                        queue.remove().also {
                            now = it.at
                            count++
                        }
                    }
                next.callback.run()
            }
        } finally {
            synchronized(lock) { controlling = false }
        }
    }
}
