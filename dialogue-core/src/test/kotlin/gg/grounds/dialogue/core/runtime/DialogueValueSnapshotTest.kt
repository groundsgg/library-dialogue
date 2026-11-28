package gg.grounds.dialogue.core.runtime

import gg.grounds.dialogue.core.definition.ArgumentValue
import gg.grounds.dialogue.core.text.LocaleContext
import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class DialogueValueSnapshotTest {
    @Test
    fun startContextIsCopiedAndIdentityValidationStaysRequired() {
        val rig = TestRig()
        val context = hashMapOf<String, ArgumentValue>("count" to ArgumentValue.of(1L))
        fun request(id: String, generation: Long, impulse: Long) =
            DialogueStart(
                id,
                "player",
                generation,
                rig.content,
                rig.bindings,
                context,
                LocaleContext("en", 0, "en"),
                PresentationPreferences(),
                rig.cancellation,
                impulse,
            )
        val start = request("request", 0, 0)
        context.clear()
        assertEquals(mapOf("count" to ArgumentValue.of(1L)), start.context)
        assertThrows<UnsupportedOperationException> { (start.context as MutableMap).clear() }
        assertThrows<IllegalArgumentException> { request(" ", 0, 0) }
        assertThrows<IllegalArgumentException> { request("request", -1, 0) }
        assertThrows<IllegalArgumentException> { request("request", 0, -1) }
    }

    @Test
    fun viewEndAndRejectionCopyListsAndRetainNullableValues() {
        val rig = TestRig()
        val choices =
            arrayListOf(
                DialogueView.ChoiceView("a", "A", DialogueView.Availability.AVAILABLE, null)
            )
        val view =
            DialogueView(
                UUID.randomUUID(),
                rig.content.contentPin(),
                "start",
                1,
                DialogueView.State.WAITING_FOR_INPUT,
                2,
                3,
                "en",
                "npc",
                "hello",
                choices,
                null,
                5,
                5,
                DialogueView.HintPhase.CHOOSE,
                "",
                null,
            )
        choices.clear()
        assertEquals(listOf("a"), view.choices.map { it.id })
        assertNull(view.selectedChoiceId)
        assertNull(view.pendingAction)
        assertThrows<UnsupportedOperationException> { (view.choices as MutableList).clear() }
        val actions =
            arrayListOf(
                gg.grounds.dialogue.core.port.ActionHandler.ActionRef(
                    UUID.randomUUID(),
                    "action",
                    "player",
                    1,
                    UUID.randomUUID(),
                    1,
                )
            )
        val end = DialogueEnd(null, null, actions)
        actions.clear()
        assertEquals(1, end.pendingActions.size)
        assertNull(end.sessionId)
        assertNull(end.reason)
        assertThrows<UnsupportedOperationException> { (end.pendingActions as MutableList).clear() }
        val problems =
            arrayListOf(
                gg.grounds.dialogue.core.validation.ValidationReport.Problem(
                    "code",
                    gg.grounds.dialogue.core.validation.ValidationReport.Severity.ERROR,
                    "file",
                    "path",
                    null,
                    "message",
                )
            )
        val rejected = DialogueStartResult.Rejected(null, problems)
        problems.clear()
        assertEquals(1, rejected.problems.size)
        assertNull(rejected.code)
        assertThrows<UnsupportedOperationException> { (rejected.problems as MutableList).clear() }
    }
}
