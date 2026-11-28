package gg.grounds.dialogue.minestom.input

import gg.grounds.dialogue.presentation.WidgetFrame
import java.time.Duration
import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class InputValueSnapshotTest {
    @Test
    fun profileOwnsTriggersEvenAfterCallerMutation() {
        val open = hashSetOf(InputProfile.Trigger.USE)
        val confirm = hashSetOf(InputProfile.Trigger.ATTACK, InputProfile.Trigger.USE)
        val profile =
            InputProfile(open, confirm, InputProfile.Trigger.ATTACK, true, Duration.ofMillis(50))
        val hash = profile.hashCode()
        open.clear()
        confirm.clear()
        assertEquals(setOf(InputProfile.Trigger.USE), profile.open)
        assertEquals(setOf(InputProfile.Trigger.ATTACK, InputProfile.Trigger.USE), profile.confirm)
        assertEquals(hash, profile.hashCode())
        assertEquals(
            InputProfile(
                setOf(InputProfile.Trigger.USE),
                setOf(InputProfile.Trigger.USE, InputProfile.Trigger.ATTACK),
                InputProfile.Trigger.ATTACK,
                true,
                Duration.ofMillis(50),
            ),
            profile,
        )
        assertThrows<UnsupportedOperationException> { (profile.open as MutableSet).clear() }
        assertThrows<UnsupportedOperationException> { (profile.confirm as MutableSet).clear() }
        assertThrows<IllegalArgumentException> {
            InputProfile(
                setOf(InputProfile.Trigger.SWAP_HANDS),
                setOf(InputProfile.Trigger.USE),
                InputProfile.Trigger.USE,
                false,
                Duration.ofMillis(50),
            )
        }
        assertThrows<IllegalArgumentException> {
            InputProfile(
                setOf(InputProfile.Trigger.USE),
                setOf(InputProfile.Trigger.USE),
                InputProfile.Trigger.ATTACK,
                false,
                Duration.ofMillis(50),
            )
        }
    }

    @Test
    fun targetSnapshotOwnsChoiceAndNavigationOffers() {
        val bounds = WidgetFrame.Rect(1.0, 2.0, 3.0, 4.0)
        val button =
            WidgetFrame.NavigationButton.page(WidgetFrame.NavigationDirection.NEXT, bounds, 4)
        val choices = hashMapOf("yes" to bounds)
        val navigation = hashMapOf(WidgetFrame.NavigationDirection.NEXT to button)
        val snapshot = TargetSnapshot(UUID.randomUUID(), 2, 3, 4, choices, 5, navigation)
        choices.clear()
        navigation.clear()
        assertEquals(mapOf("yes" to bounds), snapshot.choices)
        assertEquals(mapOf(WidgetFrame.NavigationDirection.NEXT to button), snapshot.navigation)
        assertThrows<UnsupportedOperationException> { (snapshot.choices as MutableMap).clear() }
        assertThrows<UnsupportedOperationException> { (snapshot.navigation as MutableMap).clear() }
    }
}
