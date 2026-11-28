package gg.grounds.dialogue.presentation

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class LayoutSnapshotOwnershipTest {
    @Test
    fun laterInputMutationCannotChangePreviouslyLaidOutReveal() {
        val graphemes = arrayListOf("A", "B")
        val advances = arrayListOf(4.0, 5.0)
        val line = TextLayout.Line(2, graphemes, advances, 9.0)
        val lines = arrayListOf(line)
        val result = TextLayout.TextLayoutResult(lines, 9.0, 16.0, null)
        graphemes.clear()
        advances.clear()
        lines.clear()
        assertEquals(listOf("A"), result.visible(3))
        assertEquals(listOf("AB"), result.visible(4))
        assertEquals(listOf(4.0, 5.0), result.lines.single().advances)
        assertThrows<UnsupportedOperationException> { (line.graphemes as MutableList).clear() }
        assertThrows<UnsupportedOperationException> { (line.advances as MutableList).clear() }
        assertThrows<UnsupportedOperationException> { (result.lines as MutableList).clear() }
    }
}
