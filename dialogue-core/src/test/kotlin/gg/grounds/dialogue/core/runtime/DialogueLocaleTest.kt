package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.definition.DialogueBuilder
import gg.grounds.dialogue.core.definition.DialogueDefinition.Choice
import gg.grounds.dialogue.core.definition.DialogueDefinition.End
import gg.grounds.dialogue.core.definition.DialogueDefinition.Message
import gg.grounds.dialogue.core.port.ActionHandler
import gg.grounds.dialogue.core.port.DialogueRenderer
import gg.grounds.dialogue.core.port.HostBindings
import gg.grounds.dialogue.core.text.LocaleContext
import gg.grounds.dialogue.core.text.ResolvedText
import gg.grounds.dialogue.core.text.TextResolver
import gg.grounds.dialogue.core.validation.HostCatalog
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class DialogueLocaleTest {
    @Test
    fun localeRefreshKeepsVisitSelectionAndCues() {
        val definition =
            DialogueBuilder.dialogue("demo:locale")
                .locales("en", "en", "de")
                .node(
                    "start",
                    Message(
                        "npc",
                        "hello",
                        "demo:wave",
                        listOf(
                            Choice("again", "c", "start", true, null),
                            Choice("leave", "bye", "end", false, null),
                        ),
                        null,
                    ),
                )
                .node("end", End("completed"))
                .build()
        val rig =
            TestRig(
                definition,
                HostCatalog(
                    "v1",
                    setOf("npc"),
                    emptyMap(),
                    emptyMap(),
                    setOf("demo:wave"),
                    emptySet(),
                    false,
                ),
            )
        val handle = rig.start()
        val old = handle.snapshot()
        val select =
            handle.submit(
                DialogueInput.Select(
                    DialogueInput.InputStamp(old.sessionId(), old.renderRevision(), 1),
                    "leave",
                )
            )
        rig.scheduler.drain()
        assertEquals(InputResult.ACCEPTED, TestRig.done(select))
        val refresh = handle.refreshLocale(LocaleContext("de", 1, "en"))
        rig.scheduler.drain()
        assertEquals(RefreshResult.UPDATED, TestRig.done(refresh))
        val after = handle.snapshot()
        assertEquals(old.nodeVisitId(), after.nodeVisitId())
        assertEquals("leave", after.selectedChoiceId())
        assertEquals("Hallo Freund", after.text())
        assertEquals("Mechaniker", after.speaker())
        assertEquals(after.totalGraphemes(), after.revealedGraphemes())
        assertTrue(after.renderRevision() > old.renderRevision())
        assertEquals(1, rig.cues.size)
        val stale =
            handle.submit(
                DialogueInput.Confirm(
                    DialogueInput.InputStamp(old.sessionId(), old.renderRevision(), 2),
                    "leave",
                )
            )
        rig.scheduler.drain()
        assertEquals(InputResult.STALE, TestRig.done(stale))
        val older = handle.refreshLocale(LocaleContext("en", 0, "en"))
        rig.scheduler.drain()
        assertEquals(RefreshResult.STALE, TestRig.done(older))
        assertEquals("de", handle.snapshot().localeTag())
    }

    @Test
    fun requestedRegionalLocaleReportsEffectiveFallback() {
        val rig = TestRig()
        val handle = rig.start()
        val future = handle.refreshLocale(LocaleContext("en-US", 1, "en"))
        rig.scheduler.drain()
        assertEquals(RefreshResult.UPDATED, TestRig.done(future))
        assertEquals("en", handle.snapshot().localeTag())
        assertEquals("Hello friend", handle.snapshot().text())
    }

    private class Controlled(val rig: TestRig = TestRig()) {
        var next: CompletableFuture<Void>? = null
        val writes = mutableListOf<DialogueView>()
        var translation: CompletableFuture<ResolvedText>? = null

        init {
            val b = rig.bindings
            val renderer = DialogueRenderer { request ->
                b.renderer().prepare(request).thenApply { delegate ->
                    object : DialogueRenderer.PresentationHandle by delegate {
                        override fun replace(
                            view: DialogueView,
                            timing: Optional<TypingTiming>,
                        ): CompletionStage<Void> {
                            writes.add(view)
                            delegate.replace(view, timing)
                            return next?.also { next = null }
                                ?: CompletableFuture.completedFuture(null)
                        }
                    }
                }
            }
            rig.bindings =
                HostBindings(
                    b.generation(),
                    b.conditions(),
                    b.actions(),
                    b.outcomes(),
                    TextResolver { request ->
                        if (
                            request.locale()?.tag() == "de" &&
                                request.key() == "hello" &&
                                translation != null
                        )
                            translation!!
                        else b.texts().resolve(request)
                    },
                    renderer,
                    b.actors(),
                    b.capabilities(),
                )
        }

        fun hold() = CompletableFuture<Void>().also { next = it }

        fun refresh(handle: DialogueHandle, revision: Long = 1): CompletionStage<RefreshResult> =
            handle.refreshLocale(LocaleContext("de", revision, "en")).also { rig.scheduler.drain() }
    }

    @Test
    fun messageCorrectionWaitsForItsAcknowledgement() {
        val f = Controlled()
        val h = f.rig.start()
        val before = h.snapshot()
        val gate = f.hold()
        val correction = f.refresh(h)
        assertEquals("Hallo Freund", h.snapshot().text())
        assertEquals(before.nodeVisitId(), h.snapshot().nodeVisitId())
        assertEquals(h.snapshot().totalGraphemes(), h.snapshot().revealedGraphemes())
        assertEquals(1, f.rig.cues.size)
        assertFalse(correction.toCompletableFuture().isDone)
        gate.complete(null)
        f.rig.scheduler.drain()
        assertEquals(RefreshResult.UPDATED, TestRig.done(correction))
    }

    @Test
    fun preferenceAcknowledgementCannotCertifyPendingTranslation() {
        val f = Controlled()
        val h = f.rig.start()
        f.translation = CompletableFuture()
        val correction = f.refresh(h)
        val preferences = h.updatePreferences(PresentationPreferences.defaults())
        f.rig.scheduler.drain()
        TestRig.done(preferences)
        assertFalse(correction.toCompletableFuture().isDone)
        val gate = f.hold()
        f.translation!!.complete(ResolvedText("Hallo Freund", "de"))
        f.rig.scheduler.drain()
        assertFalse(correction.toCompletableFuture().isDone)
        gate.complete(null)
        f.rig.scheduler.drain()
        assertEquals(RefreshResult.UPDATED, TestRig.done(correction))
    }

    @Test
    fun sameEffectiveLanguageSupersedesPendingRevision() {
        for (failure in listOf(false, true)) {
            val f = Controlled()
            val h = f.rig.start()
            val firstGate = f.hold()
            val first = f.refresh(h)
            val secondGate = f.hold()
            val second = f.refresh(h, 2)
            assertEquals(RefreshResult.STALE, TestRig.done(first))
            if (failure) firstGate.completeExceptionally(IllegalStateException("old frame"))
            else firstGate.complete(null)
            f.rig.scheduler.drain()
            assertFalse(second.toCompletableFuture().isDone)
            assertFalse(h.completion().toCompletableFuture().isDone)
            secondGate.complete(null)
            f.rig.scheduler.drain()
            assertEquals(RefreshResult.UPDATED, TestRig.done(second))
        }
    }

    @Test
    fun unpublishedSupersededTranslationCannotPublish() {
        val f = Controlled()
        val h = f.rig.start()
        f.translation = CompletableFuture()
        val first = f.refresh(h)
        val latest = h.refreshLocale(LocaleContext("en", 2, "en"))
        f.rig.scheduler.drain()
        assertEquals(RefreshResult.STALE, TestRig.done(first))
        assertEquals(RefreshResult.UPDATED, TestRig.done(latest))
        val count = f.writes.size
        f.translation!!.complete(ResolvedText("Hallo Freund", "de"))
        f.rig.scheduler.drain()
        assertEquals(count, f.writes.size)
        assertEquals("Hello friend", h.snapshot().text())
    }

    @Test
    fun currentCorrectionFailureOrTimeoutIsExceptional() {
        for (timeout in listOf(false, true)) {
            val f = Controlled()
            val h = f.rig.start()
            val gate = f.hold()
            val correction = f.refresh(h)
            if (timeout) f.rig.scheduler.advance(Duration.ofSeconds(2))
            else {
                gate.completeExceptionally(IllegalStateException("current frame"))
                f.rig.scheduler.drain()
            }
            assertTrue(correction.toCompletableFuture().isCompletedExceptionally)
            assertEquals(DialogueEndReason.FAILED, TestRig.done(h.completion()).reason())
            assertEquals(
                if (timeout) "PROVIDER_TIMEOUT" else "RENDER_FAILED",
                h.snapshot().notice(),
            )
        }
    }

    @Test
    fun stopWinsBeforeAcknowledgementsAreDrained() {
        for (failure in listOf(false, true)) {
            val f = Controlled()
            val h = f.rig.start()
            val gate = f.hold()
            val correction = f.refresh(h)
            h.stop(DialogueEndReason.CANCELLED)
            if (failure) gate.completeExceptionally(IllegalStateException("late frame"))
            else gate.complete(null)
            f.rig.scheduler.drain()
            assertEquals(RefreshResult.ENDED, TestRig.done(correction))
            assertEquals(DialogueEndReason.CANCELLED, TestRig.done(h.completion()).reason())
        }
    }

    private fun actionRig(
        response: CompletableFuture<ActionHandler.ActionResult>,
        calls: java.util.concurrent.atomic.AtomicInteger,
    ): TestRig {
        val definition =
            DialogueBuilder.dialogue("demo:busy-locale")
                .locales("en", "en", "de")
                .node("start", Message("npc", "hello", null, emptyList(), "action"))
                .node(
                    "action",
                    gg.grounds.dialogue.core.definition.DialogueDefinition.Action(
                        "demo:job",
                        emptyMap(),
                        "next",
                        "next",
                        "next",
                        "next",
                    ),
                )
                .node("next", Message("npc", "bye", null, emptyList(), "end"))
                .node("end", End("completed"))
                .build()
        val rig =
            TestRig(
                definition,
                HostCatalog(
                    "v1",
                    setOf("npc"),
                    emptyMap(),
                    mapOf("demo:job" to HostCatalog.ProviderSpec(emptyMap(), true)),
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        val b = rig.bindings
        val action =
            object : ActionHandler {
                override fun execute(
                    request: ActionHandler.ActionRequest
                ): CompletionStage<ActionHandler.ActionResult> {
                    calls.incrementAndGet()
                    return response
                }

                override fun reconcile(
                    reference: ActionHandler.ActionRef
                ): CompletionStage<ActionHandler.ActionStatus> =
                    CompletableFuture.completedFuture(ActionHandler.ActionStatus.PENDING)
            }
        rig.bindings =
            HostBindings(
                b.generation(),
                b.conditions(),
                mapOf("demo:job" to action),
                b.outcomes(),
                b.texts(),
                b.renderer(),
                b.actors(),
                b.capabilities(),
            )
        return rig
    }

    @Test
    fun busyCorrectionAcknowledgesWithoutRedispatchOrProviderCompletion() {
        val response = CompletableFuture<ActionHandler.ActionResult>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val f = Controlled(actionRig(response, calls))
        val h = f.rig.start()
        h.submit(DialogueInputTest.confirm(h, 1))
        f.rig.scheduler.drain()
        h.submit(DialogueInputTest.confirm(h, 2))
        f.rig.scheduler.drain()
        assertEquals("action", h.snapshot().nodeId())
        val gate = f.hold()
        val correction = f.refresh(h)
        assertFalse(correction.toCompletableFuture().isDone)
        gate.complete(null)
        f.rig.scheduler.drain()
        assertEquals(RefreshResult.UPDATED, TestRig.done(correction))
        assertFalse(response.isDone)
        assertEquals(1, calls.get())
        response.complete(ActionHandler.ActionResult.SUCCESS)
        f.rig.scheduler.drain()
        assertEquals("Tschüss", h.snapshot().text())
        assertEquals(1, calls.get())
    }

    @Test
    fun acknowledgedCorrectionMayAdvanceVisitButObsoleteFailureIsStale() {
        for (failure in listOf(false, true)) {
            val response = CompletableFuture<ActionHandler.ActionResult>()
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val f = Controlled(actionRig(response, calls))
            val h = f.rig.start()
            h.submit(DialogueInputTest.confirm(h, 1))
            f.rig.scheduler.drain()
            h.submit(DialogueInputTest.confirm(h, 2))
            f.rig.scheduler.drain()
            val gate = f.hold()
            val correction = f.refresh(h)
            response.complete(ActionHandler.ActionResult.SUCCESS)
            f.rig.scheduler.drain()
            assertEquals("next", h.snapshot().nodeId())
            if (failure) gate.completeExceptionally(IllegalStateException("obsolete busy frame"))
            else gate.complete(null)
            f.rig.scheduler.drain()
            assertEquals(
                if (failure) RefreshResult.STALE else RefreshResult.UPDATED,
                TestRig.done(correction),
            )
            assertFalse(h.completion().toCompletableFuture().isDone)
            val input = h.submit(DialogueInputTest.confirm(h, 3))
            f.rig.scheduler.drain()
            assertEquals(InputResult.REVEAL_ONLY, TestRig.done(input))
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun selectionAfterPublicationKeepsSuccessButObsoleteErrorIsStale() {
        for (failure in listOf(false, true)) {
            val definition =
                DialogueBuilder.dialogue("demo:selection-ack")
                    .locales("en", "en", "de")
                    .node(
                        "start",
                        Message(
                            "npc",
                            "hello",
                            "demo:wave",
                            listOf(
                                Choice("first", "c", "next", true, null),
                                Choice("second", "bye", "next", false, null),
                            ),
                            null,
                        ),
                    )
                    .node("next", Message("npc", "bye", null, emptyList(), "end"))
                    .node("end", End("completed"))
                    .build()
            val f = Controlled(TestRig(definition))
            val h = f.rig.start()
            val selected =
                h.submit(
                    DialogueInput.Select(
                        DialogueInput.InputStamp(
                            h.snapshot().sessionId(),
                            h.snapshot().renderRevision(),
                            1,
                        ),
                        "second",
                    )
                )
            f.rig.scheduler.drain()
            assertEquals(InputResult.ACCEPTED, TestRig.done(selected))
            val visit = h.snapshot().nodeVisitId()
            val gate = f.hold()
            val correction = f.refresh(h)
            val revision = h.snapshot().renderRevision()
            assertEquals("second", h.snapshot().selectedChoiceId())
            val changed =
                h.submit(
                    DialogueInput.Select(
                        DialogueInput.InputStamp(h.snapshot().sessionId(), revision, 2),
                        "first",
                    )
                )
            f.rig.scheduler.drain()
            assertEquals(InputResult.ACCEPTED, TestRig.done(changed))
            assertEquals(revision, h.snapshot().renderRevision())
            if (failure) gate.completeExceptionally(IllegalStateException("old selection"))
            else gate.complete(null)
            f.rig.scheduler.drain()
            assertEquals(
                if (failure) RefreshResult.STALE else RefreshResult.UPDATED,
                TestRig.done(correction),
            )
            assertEquals(visit, h.snapshot().nodeVisitId())
            assertEquals("first", h.snapshot().selectedChoiceId())
            assertEquals(1, f.rig.cues.size)
            assertFalse(h.completion().toCompletableFuture().isDone)
        }
    }

    @Test
    fun providerBusyMissingStampDoesNotConsumeImpulse() {
        val response = CompletableFuture<ActionHandler.ActionResult>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val f = Controlled(actionRig(response, calls))
        val h = f.rig.start()
        h.submit(DialogueInputTest.confirm(h, 1))
        f.rig.scheduler.drain()
        h.submit(DialogueInputTest.confirm(h, 2))
        f.rig.scheduler.drain()
        val before = h.snapshot()
        val count = f.writes.size
        val missing = h.submit(DialogueInput.Confirm(null, null))
        f.rig.scheduler.drain()
        assertEquals(InputResult.INVALID, TestRig.done(missing))
        assertSame(before, h.snapshot())
        assertEquals(count, f.writes.size)
        val busy = h.submit(DialogueInputTest.confirm(h, 3))
        f.rig.scheduler.drain()
        assertEquals(InputResult.BUSY, TestRig.done(busy))
        assertEquals(1, calls.get())
        response.complete(ActionHandler.ActionResult.SUCCESS)
        f.rig.scheduler.drain()
        val valid = h.submit(DialogueInputTest.confirm(h, 4))
        f.rig.scheduler.drain()
        assertEquals(InputResult.REVEAL_ONLY, TestRig.done(valid))
    }

    @Test
    fun busyCorrectionFailureTimeoutAndStopUseOriginalDeadlineAndTerminalOrdering() {
        for (mode in listOf("error", "timeout", "stop")) {
            val response = CompletableFuture<ActionHandler.ActionResult>()
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val f = Controlled(actionRig(response, calls))
            val h = f.rig.start()
            h.submit(DialogueInputTest.confirm(h, 1))
            f.rig.scheduler.drain()
            h.submit(DialogueInputTest.confirm(h, 2))
            f.rig.scheduler.drain()
            val gate = f.hold()
            val correction = f.refresh(h)
            when (mode) {
                "error" -> gate.completeExceptionally(IllegalStateException("busy frame"))
                "timeout" -> f.rig.scheduler.advance(Duration.ofSeconds(2))
                else -> h.stop(DialogueEndReason.HOST_CLOSED)
            }
            f.rig.scheduler.drain()
            if (mode == "stop") {
                assertEquals(RefreshResult.ENDED, TestRig.done(correction))
                assertEquals(DialogueEndReason.HOST_CLOSED, TestRig.done(h.completion()).reason())
            } else {
                assertTrue(correction.toCompletableFuture().isCompletedExceptionally)
                assertEquals(DialogueEndReason.FAILED, TestRig.done(h.completion()).reason())
                assertEquals(
                    if (mode == "timeout") "PROVIDER_TIMEOUT" else "RENDER_FAILED",
                    h.snapshot().notice(),
                )
            }
            assertEquals(1, calls.get())
            assertFalse(response.isDone)
            gate.completeExceptionally(IllegalStateException("late frame"))
            response.complete(ActionHandler.ActionResult.SUCCESS)
            f.rig.scheduler.drain()
            assertEquals(DialogueView.State.CLOSED, h.snapshot().state())
        }
    }
}
