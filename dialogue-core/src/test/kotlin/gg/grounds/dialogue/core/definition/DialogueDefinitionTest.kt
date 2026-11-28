package gg.grounds.dialogue.core.definition

import gg.grounds.dialogue.core.definition.DialogueDefinition.Choice
import gg.grounds.dialogue.core.definition.DialogueDefinition.End
import gg.grounds.dialogue.core.definition.DialogueDefinition.Message
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class DialogueDefinitionTest {
    @Test
    fun builderAndMutationIsolation() {
        val choices =
            arrayListOf(
                Choice("ask", "question", "end", false, null),
                Choice("leave", "bye", "end", true, null),
            )
        val message = Message("mechanic", "hello", null, choices, null)
        val definition =
            DialogueBuilder.dialogue("demo:mechanic")
                .entry("start")
                .node("start", message)
                .node("end", End("completed"))
                .build()
        choices.clear()
        assertEquals(
            listOf("ask", "leave"),
            (definition.nodes["start"] as Message).choices.map { it.id },
        )
        assertThrows<UnsupportedOperationException> { (message.choices as MutableList).clear() }
        assertThrows<UnsupportedOperationException> { (definition.nodes as MutableMap).clear() }
    }

    @Test
    fun nestedCollectionsAndNodeOrderRemainSnapshots() {
        val tags = arrayListOf("en", "de")
        val required = hashSetOf("camera")
        val optional = hashSetOf("sound")
        val hidden = hashSetOf("hotbar")
        val args = hashMapOf<String, ArgumentValue>("count" to ArgumentValue.of(1L))
        val locales = DialogueDefinition.LocaleSpec("en", tags)
        val capabilities = DialogueDefinition.Capabilities(required, optional)
        val presentation = DialogueDefinition.Presentation("npc", "near", "soft", hidden)
        val condition = DialogueDefinition.Condition("test", args, false)
        val action = DialogueDefinition.Action("test", args, "a", "b", "c", "d")
        val cases = arrayListOf(DialogueDefinition.Case(condition, "end"))
        val branch = DialogueDefinition.Branch(cases, "end", "end")
        val nodes =
            linkedMapOf<String, DialogueDefinition.Node>("start" to branch, "end" to End("done"))
        val definition =
            DialogueDefinition(
                "demo:copy",
                "1",
                "start",
                locales,
                capabilities,
                DialogueDefinition.Interaction(
                    DialogueDefinition.LookAway(false, 0.0, 0, 0.0),
                    4.0,
                ),
                presentation,
                nodes,
            )
        tags.clear()
        required.clear()
        optional.clear()
        hidden.clear()
        args.clear()
        cases.clear()
        nodes.clear()
        assertEquals(listOf("en", "de"), locales.supported)
        assertEquals(setOf("camera"), capabilities.required)
        assertEquals(setOf("sound"), capabilities.optional)
        assertEquals(setOf("hotbar"), presentation.hideHud)
        assertEquals(mapOf("count" to ArgumentValue.of(1L)), condition.arguments)
        assertEquals(condition.arguments, action.arguments)
        assertEquals(listOf(DialogueDefinition.Case(condition, "end")), branch.cases)
        assertEquals(listOf("start", "end"), definition.nodes.keys.toList())
        assertThrows<UnsupportedOperationException> { (locales.supported as MutableList).clear() }
        assertThrows<UnsupportedOperationException> {
            (capabilities.required as MutableSet).clear()
        }
        assertThrows<UnsupportedOperationException> {
            (capabilities.optional as MutableSet).clear()
        }
        assertThrows<UnsupportedOperationException> { (presentation.hideHud as MutableSet).clear() }
        assertThrows<UnsupportedOperationException> { (condition.arguments as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (action.arguments as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (branch.cases as MutableList).clear() }
    }

    @Test
    fun normalizedNumbersRetainValueEqualityHashAndRepresentation() {
        val number = ArgumentValue.Number(java.math.BigDecimal("12.300"))
        val normalized = ArgumentValue.Number(java.math.BigDecimal("12.3"))
        assertEquals(java.math.BigDecimal("12.3"), number.value)
        assertEquals(normalized, number)
        assertEquals(normalized.hashCode(), number.hashCode())
        assertEquals("Number[value=12.3]", number.toString())
    }

    @Test
    fun duplicateNodesNeverOverwriteContent() {
        val builder = DialogueBuilder.dialogue("demo:test").node("end", End("completed"))
        assertThrows<IllegalArgumentException> { builder.node("end", End("cancelled")) }
    }

    @Test
    fun messageHasExactlyOneContinuation() {
        assertThrows<IllegalArgumentException> { Message("npc", "line", null, emptyList(), null) }
        assertThrows<IllegalArgumentException> {
            Message("npc", "line", null, listOf(Choice("c", "c", "end", false, null)), "end")
        }
    }
}
