package gg.grounds.dialogue.core.internal

/** Reveal arithmetic only; the caller owns clocks, timers, transitions, and publication. */
internal object SessionReveal {
    data class Progress(val revealedGraphemes: Int, val complete: Boolean)

    fun initial(totalGraphemes: Int, delayNanos: Long, revealAll: Boolean): Progress {
        val complete = revealAll || delayNanos == 0L || totalGraphemes == 0
        return Progress(if (complete) totalGraphemes else 0, complete)
    }

    fun advance(totalGraphemes: Int, elapsedNanos: Long, delayNanos: Long): Progress {
        val count =
            minOf(
                    totalGraphemes.toLong(),
                    maxOf(
                        0L,
                        if (delayNanos == 0L) totalGraphemes.toLong()
                        else elapsedNanos / delayNanos,
                    ),
                )
                .toInt()
        return Progress(count, count >= totalGraphemes)
    }

    fun endNanos(enteredNanos: Long, totalGraphemes: Int, delayNanos: Long): Long =
        enteredNanos + totalGraphemes * delayNanos

    fun rebaseEnteredNanos(nowNanos: Long, revealedGraphemes: Int, delayNanos: Long): Long =
        nowNanos - revealedGraphemes * delayNanos
}
