package gg.grounds.dialogue.presentation

import gg.grounds.dialogue.core.runtime.DialogueView
import gg.grounds.dialogue.core.runtime.DialogueView.ChoiceView
import java.util.UUID
import java.util.concurrent.CompletionStage

public class ChoiceViewport {
    /** Optional presentation capability; browsing never submits a core selection. */
    public fun interface Controller {
        /**
         * Requests a page for the expected semantic view; false means it was not accepted as
         * current. This changes presentation only and neither submits a semantic selection nor
         * acknowledges input.
         */
        public fun setChoiceStart(expected: DialogueView, start: Int): CompletionStage<Boolean>
    }

    /** Owned by one presentation; reveal/locale refreshes preserve an explicit page. */
    public class Cursor {
        private var session: UUID? = null
        private var visit = 0L
        private var selection: String? = null
        private var start = 0

        internal fun copy(): Cursor =
            Cursor().also {
                it.session = session
                it.visit = visit
                it.selection = selection
                it.start = start
            }

        /**
         * Updates this cursor for the view and positive capacity. Session, visit or selection
         * changes reset to the selected choice page; otherwise a valid explicit page survives
         * reveal/locale updates.
         */
        public fun startFor(view: DialogueView, capacity: Int): Int {
            val viewport = ChoiceViewport()
            start =
                if (
                    view.sessionId != session ||
                        view.nodeVisitId != visit ||
                        view.selectedChoiceId != selection
                ) {
                    viewport.window(view.choices, view.selectedChoiceId, capacity).start
                } else {
                    viewport.window(view.choices, view.selectedChoiceId, capacity, start).start
                }
            session = view.sessionId
            visit = view.nodeVisitId
            selection = view.selectedChoiceId
            return start
        }

        /**
         * Attempts an aligned, in-range page offset after reconciling this cursor with the supplied
         * view. Returns false for an invalid offset and never submits a semantic choice. Capacity
         * must be positive.
         */
        public fun browse(view: DialogueView, capacity: Int, next: Int): Boolean {
            startFor(view, capacity)
            if (next < 0 || next % capacity != 0 || next >= view.choices.size) return false
            start = next
            return true
        }
    }

    public class ChoiceWindow(
        start: Int,
        choices: List<ChoiceView>,
        selectedIndex: Int,
        total: Int,
    ) {
        /** Zero-based choice offset of this window. */
        @get:JvmName("start") public val start: Int = start
        /** Unmodifiable snapshot of the supplied choice offers. */
        @get:JvmName("choices")
        public val choices: List<ChoiceView> = java.util.List.copyOf(choices)
        /** Index within this window, or -1 when the selection is outside it or absent. */
        @get:JvmName("selectedIndex") public val selectedIndex: Int = selectedIndex
        /** Stored total number of choices in the full offer. */
        @get:JvmName("total") public val total: Int = total

        override fun equals(other: Any?): Boolean =
            other is ChoiceWindow &&
                start == other.start &&
                choices == other.choices &&
                selectedIndex == other.selectedIndex &&
                total == other.total

        override fun hashCode(): Int =
            ((start * 31 + choices.hashCode()) * 31 + selectedIndex) * 31 + total

        override fun toString(): String =
            "ChoiceWindow[start=$start, choices=$choices, selectedIndex=$selectedIndex, total=$total]"
    }

    /**
     * Returns a copied choice window for a positive capacity. A supplied requestedStart is clamped
     * and aligned to a page; otherwise selection determines the page. For nonempty offers, a
     * nonnull unoffered selection throws IllegalArgumentException. Empty offers return an empty
     * window with selection index -1 regardless of selectedId.
     */
    public fun window(choices: List<ChoiceView>, selectedId: String?, capacity: Int): ChoiceWindow =
        window(choices, selectedId, capacity, null)

    /**
     * Returns a copied choice window for a positive capacity. A supplied requestedStart is clamped
     * and aligned to a page; otherwise selection determines the page. For nonempty offers, a
     * nonnull unoffered selection throws IllegalArgumentException. Empty offers return an empty
     * window with selection index -1 regardless of selectedId.
     */
    public fun window(
        choices: List<ChoiceView>,
        selectedId: String?,
        capacity: Int,
        requestedStart: Int?,
    ): ChoiceWindow {
        require(capacity >= 1) { "Positive viewport capacity required" }
        if (choices.isEmpty()) return ChoiceWindow(0, emptyList(), -1, 0)
        val selected = choices.indexOfFirst { it.id == selectedId }
        if (selected < 0 && selectedId != null)
            throw IllegalArgumentException("Selection is not offered")
        val start =
            requestedStart?.let {
                minOf(maxOf(0, it) / capacity * capacity, (choices.size - 1) / capacity * capacity)
            } ?: (maxOf(0, selected) / capacity * capacity)
        return ChoiceWindow(
            start,
            choices.subList(start, minOf(start + capacity, choices.size)),
            if (selected < start || selected >= start + capacity) -1 else selected - start,
            choices.size,
        )
    }
}
