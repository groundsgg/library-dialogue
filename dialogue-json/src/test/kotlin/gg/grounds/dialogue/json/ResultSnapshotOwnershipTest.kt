package gg.grounds.dialogue.json

import gg.grounds.dialogue.core.validation.ValidationReport
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class ResultSnapshotOwnershipTest {
    @Test
    fun resultDiagnosticsRemainStableAfterCallerMutation() {
        val problem =
            ValidationReport.Problem(
                "invalid",
                ValidationReport.Severity.ERROR,
                null,
                null,
                null,
                "invalid input",
            )
        val problems = arrayListOf(problem)
        val decode = DialogueJsonCodec.DecodeResult(problems, null)
        val context = DialogueJsonCodec.ContextResult(problems, null)
        val reload = DialogueCatalogLoader.ReloadResult(problems, null, false)
        problems.clear()
        assertEquals(listOf(problem), decode.problems)
        assertEquals(listOf(problem), context.problems)
        assertEquals(listOf(problem), reload.problems)
        assertFalse(decode.isValid())
        assertFalse(context.isValid())
        assertFalse(reload.isValid())
        assertThrows<UnsupportedOperationException> { (decode.problems as MutableList).clear() }
        assertThrows<UnsupportedOperationException> { (context.problems as MutableList).clear() }
        assertThrows<UnsupportedOperationException> { (reload.problems as MutableList).clear() }
    }
}
