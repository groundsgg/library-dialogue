package gg.grounds.dialogue.minestom.input

import java.time.Duration
import java.util.Collections
import java.util.HashSet

/** Minecraft actions, independent of the physical key chosen by the player. */
@JvmSuppressWildcards
public class InputProfile(
    open: Set<Trigger>,
    confirm: Set<Trigger>,
    /** Primary confirmation trigger, required to belong to confirm. */
    @get:JvmName("primaryConfirm") public val primaryConfirm: Trigger,
    /** Whether scrolling is enabled by this profile. */
    @get:JvmName("scroll") public val scroll: Boolean,
    /** Opening quiet period, between 50 milliseconds and 2 seconds inclusive. */
    @get:JvmName("quietPeriod") public val quietPeriod: Duration,
) {
    public enum class Trigger {
        ATTACK,
        USE,
        SWAP_HANDS,
    }

    private val copiedOpen = Collections.unmodifiableSet(HashSet(open))
    private val copiedConfirm = Collections.unmodifiableSet(HashSet(confirm))

    /** Unmodifiable copy of opening triggers; swap-hands is not allowed. */
    @get:JvmName("open") public val open: Set<Trigger> = copiedOpen
    /** Unmodifiable nonempty copy of confirmation triggers. */
    @get:JvmName("confirm") public val confirm: Set<Trigger> = copiedConfirm

    init {
        if (
            open.isEmpty() ||
                Trigger.SWAP_HANDS in open ||
                confirm.isEmpty() ||
                primaryConfirm !in confirm ||
                quietPeriod < Duration.ofMillis(50) ||
                quietPeriod > Duration.ofSeconds(2)
        ) {
            throw IllegalArgumentException("Invalid controls")
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is InputProfile &&
                copiedOpen == other.copiedOpen &&
                copiedConfirm == other.copiedConfirm &&
                primaryConfirm == other.primaryConfirm &&
                scroll == other.scroll &&
                quietPeriod == other.quietPeriod)

    override fun hashCode(): Int {
        var result = copiedOpen.hashCode()
        result = 31 * result + copiedConfirm.hashCode()
        result = 31 * result + primaryConfirm.hashCode()
        result = 31 * result + scroll.hashCode()
        return 31 * result + quietPeriod.hashCode()
    }

    override fun toString(): String =
        "InputProfile[open=$copiedOpen, confirm=$copiedConfirm, " +
            "primaryConfirm=$primaryConfirm, scroll=$scroll, quietPeriod=$quietPeriod]"

    public companion object {
        /**
         * Returns USE opening, USE/SWAP_HANDS confirmation with USE primary, scrolling enabled and
         * a 350 ms quiet period. The trigger sets remain copied value data.
         */
        @JvmStatic
        public fun defaults(): InputProfile =
            InputProfile(
                setOf(Trigger.USE),
                setOf(Trigger.USE, Trigger.SWAP_HANDS),
                Trigger.USE,
                true,
                Duration.ofMillis(350),
            )
    }
}
