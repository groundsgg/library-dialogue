package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.text.LocaleContext
import java.time.Duration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MessageRevealDurationTest {
    private fun start(rig: TestRig, preferences: PresentationPreferences): DialogueHandle {
        val request = rig.request("timed")
        val result =
            rig.runtime.start(
                DialogueStart(
                    request.requestId,
                    request.audienceId,
                    request.hostGeneration,
                    request.content,
                    request.bindings,
                    request.context,
                    request.locale,
                    preferences,
                    request.cancellation,
                    request.openingImpulse,
                )
            )
        rig.scheduler.drain()
        return (TestRig.done(result) as DialogueStartResult.Started).handle
    }

    @Test
    fun localizedTextUsesNodeDurationAndDefaultsRemainAvailable() {
        val rig = TestRig()
        val handle =
            start(
                rig,
                PresentationPreferences()
                    .withMessageDurations(mapOf("start" to Duration.ofSeconds(3))),
            )
        val first = rig.timings.last().second.orElseThrow()
        assertEquals(3_000_000_000L, first.endNanos - first.enteredNanos)
        rig.scheduler.advanceBatched(Duration.ofMillis(1500))
        assertEquals(handle.snapshot().totalGraphemes / 2, handle.snapshot().revealedGraphemes)
        rig.scheduler.advanceBatched(Duration.ofMillis(1500))
        assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
        handle.refreshLocale(LocaleContext("de", 1, "en"))
        rig.scheduler.drain()
        assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
    }

    @Test
    fun manualSkipIsImmediateAndNextUnlistedNodeKeepsDefaultSpeed() {
        val rig = TestRig()
        val handle =
            start(
                rig,
                PresentationPreferences()
                    .withMessageDurations(mapOf("start" to Duration.ofSeconds(3))),
            )
        rig.scheduler.advanceBatched(Duration.ofMillis(500))
        val skip = handle.submit(DialogueInputTest.confirm(handle, 1))
        rig.scheduler.drain()
        assertEquals(InputResult.REVEAL_ONLY, TestRig.done(skip))
        assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
        assertEquals(handle.snapshot().totalGraphemes, handle.snapshot().revealedGraphemes)
        handle.submit(DialogueInputTest.confirm(handle, 2))
        rig.scheduler.drain()
        assertEquals("bye", handle.snapshot().nodeId)
        assertEquals(35_000_000L, rig.timings.last().second.orElseThrow().graphemeDelayNanos)
        rig.scheduler.advanceBatched(Duration.ofMillis(245))
        assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
    }

    @Test
    fun preferenceHandoffRetainsProgressAndUsesNewDuration() {
        val rig = TestRig()
        val handle =
            start(
                rig,
                PresentationPreferences()
                    .withMessageDurations(mapOf("start" to Duration.ofSeconds(3))),
            )
        rig.scheduler.advanceBatched(Duration.ofMillis(1500))
        assertEquals(6, handle.snapshot().revealedGraphemes)
        val changed =
            handle.updatePreferences(
                PresentationPreferences()
                    .withMessageDurations(mapOf("start" to Duration.ofSeconds(6)))
            )
        rig.scheduler.drain()
        TestRig.done(changed)
        assertEquals(6, handle.snapshot().revealedGraphemes)
        rig.scheduler.advance(Duration.ofMillis(500))
        assertEquals(7, handle.snapshot().revealedGraphemes)
    }

    @Test
    fun differentLocalizedGraphemeCountsAndEmptyTextUseSafeTiming() {
        for (line in listOf("Short", "A much longer localized sentence", "", "e\u0301👩‍🚀")) {
            val rig = TestRig()
            val previous = rig.bindings
            val resolver =
                gg.grounds.dialogue.core.text.TextResolver { request ->
                    previous.texts.resolve(request).thenApply { resolved ->
                        if (request.key == "hello")
                            gg.grounds.dialogue.core.text.ResolvedText(line, "de")
                        else resolved
                    }
                }
            rig.bindings =
                gg.grounds.dialogue.core.port.HostBindings(
                    previous.generation,
                    previous.conditions,
                    previous.actions,
                    previous.outcomes,
                    resolver,
                    previous.renderer,
                    previous.actors,
                    previous.capabilities,
                )
            val handle =
                start(
                    rig,
                    PresentationPreferences()
                        .withMessageDurations(mapOf("start" to Duration.ofSeconds(3))),
                )
            if (line.isEmpty()) {
                assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
                assertTrue(rig.timings.last().second.isEmpty)
            } else {
                val timing = rig.timings.last().second.orElseThrow()
                val total = handle.snapshot().totalGraphemes
                val elapsed = timing.endNanos - timing.enteredNanos
                assertTrue(elapsed in 3_000_000_000L until 3_000_000_000L + total)
                rig.scheduler.advanceBatched(Duration.ofNanos(elapsed))
                assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
            }
        }
    }

    @Test
    fun zeroDelayStillRevealsImmediately() {
        val rig = TestRig()
        val handle =
            start(
                rig,
                PresentationPreferences(graphemeDelay = Duration.ZERO)
                    .withMessageDurations(mapOf("start" to Duration.ofSeconds(3))),
            )
        assertEquals(DialogueView.State.WAITING_FOR_INPUT, handle.snapshot().state)
        assertTrue(rig.timings.last().second.isEmpty)
    }

    @Test
    fun retryIdentityIncludesDurationsRegardlessOfMapOrder() {
        val rig = TestRig()
        val request = rig.request("retry")
        fun timed(durations: Map<String, Duration>) =
            DialogueStart(
                request.requestId,
                request.audienceId,
                request.hostGeneration,
                request.content,
                request.bindings,
                request.context,
                request.locale,
                request.preferences.withMessageDurations(durations),
                request.cancellation,
                request.openingImpulse,
            )
        val durations =
            linkedMapOf("start" to Duration.ofSeconds(3), "bye" to Duration.ofSeconds(2))
        val first = rig.runtime.start(timed(durations))
        assertSame(
            first,
            rig.runtime.start(timed(durations.entries.reversed().associate { it.toPair() })),
        )
        val conflict = rig.runtime.start(timed(durations + ("start" to Duration.ofSeconds(4))))
        assertTrue(conflict.toCompletableFuture().isDone)
        assertEquals(
            "START_REQUEST_CONFLICT",
            (TestRig.done(conflict) as DialogueStartResult.Rejected).code,
        )
        rig.scheduler.drain()
    }

    @Test
    fun durationMapIsValidatedAndCopiedWithoutChangingOriginalPreferences() {
        val values = mutableMapOf("start" to Duration.ofSeconds(3))
        val base = PresentationPreferences()
        val timed = base.withMessageDurations(values)
        values.clear()
        assertEquals(Duration.ofSeconds(3), timed.messageDurations["start"])
        assertTrue(base.messageDurations.isEmpty())
        assertNotEquals(base, timed)
        assertThrows(UnsupportedOperationException::class.java) {
            (timed.messageDurations as MutableMap<String, Duration>)["bad"] = Duration.ofSeconds(1)
        }
        for (invalid in listOf(Duration.ZERO, Duration.ofNanos(-1), Duration.ofSeconds(61))) {
            assertThrows(IllegalArgumentException::class.java) {
                base.withMessageDurations(mapOf("start" to invalid))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            base.withMessageDurations(mapOf("" to Duration.ofSeconds(1)))
        }
    }
}
