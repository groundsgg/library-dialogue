package gg.grounds.dialogue.minestom.input

/** A client slot history is reset only by this connection's outstanding fence. */
public class SlotCursor(slot: Int, private val generation: Long) {
    private var slot = slot
    private var pending: Int? = null

    init {
        validate(slot)
    }

    /**
     * Records a hotbar slot in 0..8 and returns wrapped direction -1, 0 or 1; it does not submit
     * input.
     */
    @Synchronized
    public fun scroll(next: Int): Int {
        validate(next)
        val delta = Math.floorMod(next - slot, 9)
        slot = next
        return if (delta == 0) 0 else if (delta <= 4) 1 else -1
    }

    /** Returns the most recently recorded client slot under this cursor's monitor. */
    @Synchronized public fun slot(): Int = slot

    /**
     * Replaces the one outstanding client fence ID; only a matching connection response may reset
     * history.
     */
    @Synchronized
    public fun fence(id: Int) {
        pending = id
    }

    /** Returns whether this cursor has an outstanding fence. */
    @Synchronized public fun awaiting(): Boolean = pending != null

    /** Returns whether id is the currently outstanding fence, without consuming it. */
    @Synchronized public fun matches(id: Int): Boolean = pending == id

    /**
     * Validates anchor in 0..8, then consumes only a matching fence and connection generation. On
     * success resets the slot to anchor; unrelated responses return false without resetting
     * history.
     */
    @Synchronized
    public fun pong(id: Int, generation: Long, anchor: Int): Boolean {
        validate(anchor)
        if (this.generation != generation || !matches(id)) return false
        slot = anchor
        pending = null
        return true
    }

    public companion object {
        private fun validate(slot: Int) {
            require(slot in 0..8) { "slot" }
        }
    }
}
