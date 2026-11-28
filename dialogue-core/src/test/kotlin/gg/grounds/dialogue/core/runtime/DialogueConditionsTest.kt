package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.definition.DialogueBuilder
import gg.grounds.dialogue.core.definition.DialogueDefinition.*
import gg.grounds.dialogue.core.port.ConditionProvider
import gg.grounds.dialogue.core.port.HostBindings
import gg.grounds.dialogue.core.text.ResolvedText
import gg.grounds.dialogue.core.validation.HostCatalog
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class DialogueConditionsTest {
    @Test
    fun conditionChangedBeforeConfirm() {
        val condition = Condition("demo:ok", emptyMap(), false)
        val definition =
            DialogueBuilder.dialogue("demo:choices")
                .node(
                    "start",
                    Message(
                        "npc",
                        "hello",
                        null,
                        listOf(
                            Choice("offer", "c", "end", true, condition),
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
                    mapOf("demo:ok" to HostCatalog.ProviderSpec(emptyMap(), false)),
                    emptyMap(),
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        val available = AtomicReference(ConditionProvider.ConditionResult.TRUE)
        rig.bindings =
            HostBindings(
                "conditions",
                mapOf(
                    "demo:ok" to
                        ConditionProvider {
                            CompletableFuture.completedFuture(available.get())
                        }
                ),
                emptyMap(),
                null,
                rig.bindings.texts(),
                rig.bindings.renderer(),
                null,
                emptySet(),
            )
        val handle = rig.start()
        assertEquals("offer", handle.snapshot().selectedChoiceId())
        handle.submit(DialogueInputTest.confirm(handle, 1))
        rig.scheduler.drain()
        available.set(ConditionProvider.ConditionResult.FALSE)
        val result = handle.submit(DialogueInputTest.confirm(handle, 2))
        rig.scheduler.drain()
        assertEquals(InputResult.STALE, TestRig.done(result))
        assertEquals("start", handle.snapshot().nodeId())
        assertEquals("leave", handle.snapshot().selectedChoiceId())
        assertEquals(listOf("leave"), handle.snapshot().choices().map { it.id })
    }

    @Test
    fun unavailableIncludingNegationIsNotFalse() {
        val condition = Condition("demo:unknown", emptyMap(), true)
        val definition =
            DialogueBuilder.dialogue("demo:branch")
                .node("start", Branch(listOf(Case(condition, "wrong")), "wrong", "safe"))
                .node("wrong", Message("npc", "hello", null, emptyList(), "end"))
                .node("safe", Message("npc", "bye", null, emptyList(), "end"))
                .node("end", End("completed"))
                .build()
        val rig =
            TestRig(
                definition,
                HostCatalog(
                    "v1",
                    setOf("npc"),
                    mapOf("demo:unknown" to HostCatalog.ProviderSpec(emptyMap(), false)),
                    emptyMap(),
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        assertEquals("safe", rig.start().snapshot().nodeId())
    }

    @Test
    fun unchangedChoiceConfirmUsesResolvedLabels() {
        val definition =
            DialogueBuilder.dialogue("demo:resolved")
                .node(
                    "start",
                    Message(
                        "npc",
                        "hello",
                        null,
                        listOf(Choice("leave", "c", "end", true, null)),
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
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        val resolver = rig.bindings.texts()
        rig.bindings =
            HostBindings(
                "translated",
                emptyMap(),
                emptyMap(),
                null,
                { request ->
                    resolver.resolve(request).thenApply { text ->
                        if (request.key() == "c") ResolvedText("Resolved answer", text.localeTag)
                        else text
                    }
                },
                rig.bindings.renderer(),
                null,
                emptySet(),
            )
        val handle = rig.start()
        handle.submit(DialogueInputTest.confirm(handle, 1))
        rig.scheduler.drain()
        val result = handle.submit(DialogueInputTest.confirm(handle, 2))
        rig.scheduler.drain()
        assertEquals(InputResult.ACCEPTED, TestRig.done(result))
        assertEquals(DialogueEndReason.COMPLETED, TestRig.done(handle.completion()).reason())
    }

    @Test
    fun branchCasesRemainOrderedAndStopFencesLateResults() {
        val keys = listOf("demo:first", "demo:second", "demo:third")
        val definition =
            DialogueBuilder.dialogue("demo:ordered-branch")
                .node("start", Message("npc", "hello", null, emptyList(), "route"))
                .node(
                    "route",
                    Branch(
                        keys.mapIndexed { index, key ->
                            Case(Condition(key, emptyMap(), false), "target$index")
                        },
                        "default",
                        "unavailable",
                    ),
                )
                .node("target0", Message("npc", "c", null, emptyList(), "end"))
                .node("target1", Message("npc", "c", null, emptyList(), "end"))
                .node("target2", Message("npc", "c", null, emptyList(), "end"))
                .node("default", Message("npc", "bye", null, emptyList(), "end"))
                .node("unavailable", Message("npc", "bye", null, emptyList(), "end"))
                .node("end", End("completed"))
                .build()
        for (scenario in listOf("positive", "default", "stopped")) {
            val rig =
                TestRig(
                    definition,
                    HostCatalog(
                        "v1",
                        setOf("npc"),
                        keys.associateWith { HostCatalog.ProviderSpec(emptyMap(), false) },
                        emptyMap(),
                        emptySet(),
                        emptySet(),
                        false,
                    ),
                )
            val calls = mutableListOf<ConditionProvider.ConditionRequest>()
            val pending = keys.associateWith {
                CompletableFuture<ConditionProvider.ConditionResult>()
            }
            rig.bindings =
                HostBindings(
                    "ordered",
                    keys.associateWith { key ->
                        ConditionProvider { request ->
                            calls.add(request)
                            pending.getValue(key)
                        }
                    },
                    emptyMap(),
                    null,
                    rig.bindings.texts(),
                    rig.bindings.renderer(),
                    null,
                    emptySet(),
                )
            val handle = rig.start()
            handle.submit(DialogueInputTest.confirm(handle, 1))
            rig.scheduler.drain()
            handle.submit(DialogueInputTest.confirm(handle, 2))
            rig.scheduler.drain()
            val branchVisit = handle.snapshot().nodeVisitId()
            assertEquals("route", handle.snapshot().nodeId())
            assertEquals(listOf(keys[0]), calls.map { it.key() })
            if (scenario == "stopped") {
                rig.cancellation.cancel(DialogueEndReason.DISCONNECTED)
                rig.scheduler.drain()
                assertEquals(DialogueView.State.CLOSED, handle.snapshot().state())
                val writes = rig.frames.size
                pending.getValue(keys[0]).complete(ConditionProvider.ConditionResult.FALSE)
                rig.scheduler.drain()
                assertEquals(listOf(keys[0]), calls.map { it.key() })
                assertEquals(DialogueView.State.CLOSED, handle.snapshot().state())
                assertEquals(branchVisit, handle.snapshot().nodeVisitId())
                assertEquals(writes, rig.frames.size)
                assertEquals(
                    DialogueEndReason.DISCONNECTED,
                    TestRig.done(handle.completion()).reason(),
                )
            } else {
                pending.getValue(keys[0]).complete(ConditionProvider.ConditionResult.FALSE)
                rig.scheduler.drain()
                assertEquals(keys.take(2), calls.map { it.key() })
                assertEquals("route", handle.snapshot().nodeId())
                pending
                    .getValue(keys[1])
                    .complete(
                        if (scenario == "positive") ConditionProvider.ConditionResult.TRUE
                        else ConditionProvider.ConditionResult.FALSE
                    )
                rig.scheduler.drain()
                if (scenario == "positive") {
                    assertEquals(keys.take(2), calls.map { it.key() })
                    assertEquals("target1", handle.snapshot().nodeId())
                } else {
                    assertEquals(keys, calls.map { it.key() })
                    assertEquals("route", handle.snapshot().nodeId())
                    pending.getValue(keys[2]).complete(ConditionProvider.ConditionResult.FALSE)
                    rig.scheduler.drain()
                    assertEquals("default", handle.snapshot().nodeId())
                }
                assertEquals(branchVisit + 1, handle.snapshot().nodeVisitId())
            }
            assertEquals(setOf(branchVisit), calls.map { it.nodeVisitId() }.toSet())
            assertEquals(setOf(handle.snapshot().sessionId()), calls.map { it.sessionId() }.toSet())
        }
    }

    @Test
    fun unavailableDefaultRemainsVisibleButCannotBeSelected() {
        val definition =
            DialogueBuilder.dialogue("demo:unavailable-default")
                .node(
                    "start",
                    Message(
                        "npc",
                        "hello",
                        null,
                        listOf(
                            Choice(
                                "default",
                                "c",
                                "preferred",
                                true,
                                Condition("demo:default", emptyMap(), true),
                            ),
                            Choice(
                                "hidden",
                                "c",
                                "preferred",
                                false,
                                Condition("demo:hidden", emptyMap(), false),
                            ),
                            Choice("leave", "bye", "fallback", false, null),
                        ),
                        null,
                    ),
                )
                .node("preferred", Message("npc", "c", null, emptyList(), "end"))
                .node("fallback", Message("npc", "bye", null, emptyList(), "end"))
                .node("end", End("completed"))
                .build()
        val rig =
            TestRig(
                definition,
                HostCatalog(
                    "v1",
                    setOf("npc"),
                    listOf("demo:default", "demo:hidden").associateWith {
                        HostCatalog.ProviderSpec(emptyMap(), false)
                    },
                    emptyMap(),
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        val defaultResult = AtomicReference(ConditionProvider.ConditionResult.UNAVAILABLE)
        rig.bindings =
            HostBindings(
                "unavailable-default",
                mapOf(
                    "demo:default" to
                        ConditionProvider {
                            CompletableFuture.completedFuture(defaultResult.get())
                        },
                    "demo:hidden" to
                        ConditionProvider {
                            CompletableFuture.completedFuture(
                                ConditionProvider.ConditionResult.FALSE
                            )
                        },
                ),
                emptyMap(),
                null,
                rig.bindings.texts(),
                rig.bindings.renderer(),
                null,
                emptySet(),
            )
        val handle = rig.start()
        assertEquals(listOf("default", "leave"), handle.snapshot().choices().map { it.id })
        assertEquals(
            DialogueView.Availability.UNAVAILABLE,
            handle.snapshot().choices()[0].availability,
        )
        assertEquals("CHOICE_UNAVAILABLE", handle.snapshot().choices()[0].unavailableReason)
        assertEquals(
            DialogueView.Availability.AVAILABLE,
            handle.snapshot().choices()[1].availability,
        )
        assertEquals("", handle.snapshot().choices()[1].unavailableReason)
        assertEquals("leave", handle.snapshot().selectedChoiceId())
        val rejected =
            handle.submit(
                DialogueInput.Select(
                    DialogueInput.InputStamp(
                        handle.snapshot().sessionId(),
                        handle.snapshot().renderRevision(),
                        1,
                    ),
                    "default",
                )
            )
        rig.scheduler.drain()
        assertEquals(InputResult.INVALID, TestRig.done(rejected))
        assertEquals("leave", handle.snapshot().selectedChoiceId())
        handle.submit(DialogueInputTest.confirm(handle, 2))
        rig.scheduler.drain()
        assertEquals(DialogueView.HintPhase.CHOOSE, handle.snapshot().hint())
        defaultResult.set(ConditionProvider.ConditionResult.FALSE)
        val changed = handle.submit(DialogueInputTest.confirm(handle, 3))
        rig.scheduler.drain()
        assertEquals(InputResult.STALE, TestRig.done(changed))
        assertEquals("start", handle.snapshot().nodeId())
        assertEquals("CHOICES_CHANGED", handle.snapshot().notice())
        assertEquals(
            DialogueView.Availability.AVAILABLE,
            handle.snapshot().choices()[0].availability,
        )
        assertEquals("leave", handle.snapshot().selectedChoiceId())
        assertEquals(DialogueView.HintPhase.CHOOSE, handle.snapshot().hint())
        val fresh = handle.submit(DialogueInputTest.confirm(handle, 4))
        rig.scheduler.drain()
        assertEquals(InputResult.ACCEPTED, TestRig.done(fresh))
        assertEquals("fallback", handle.snapshot().nodeId())
    }

    @Test
    fun automaticStepGuardStopsLongAcyclicChain() {
        val builder =
            DialogueBuilder.dialogue("demo:chain").entry("b0").node("end", End("completed"))
        for (index in 0 until 33) builder.node(
            "b$index",
            Branch(emptyList(), if (index == 32) "end" else "b${index + 1}", "end"),
        )
        val rig =
            TestRig(
                builder.build(),
                HostCatalog(
                    "v1",
                    emptySet(),
                    emptyMap(),
                    emptyMap(),
                    emptySet(),
                    emptySet(),
                    false,
                ),
            )
        val result = rig.runtime.start(rig.request("chain"))
        rig.scheduler.drain()
        assertEquals(
            "AUTOMATIC_STEP_LIMIT",
            (TestRig.done(result) as DialogueStartResult.Rejected).code(),
        )
    }
}
