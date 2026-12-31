package dev.rahul.rexwatch

import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import dev.rahul.rexwatch.core.Key
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The key row: a tap presses once, holding an arrow or Backspace repeats, a scroll presses nothing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class KeyRepeatTest {
    @get:Rule val compose = createComposeRule()
    private val keys = ArrayList<Key>()

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RexTheme(dynamic = false) {
                TerminalContent(Sample.sessions.first(), Sample.sessions.first().panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "", onKey = { keys += it })
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    @Test fun aTapPressesOnce() {
        show()
        compose.onNodeWithContentDescription("Up").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(listOf(Key.Up), keys)
    }

    @Test fun holdingRepeatsUntilLetGo() {
        show()
        val up = compose.onNodeWithContentDescription("Up")
        up.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        assertEquals("nothing before the repeat delay", 0, keys.size)
        compose.mainClock.advanceTimeBy(1_200)
        up.performTouchInput { up() }
        val held = keys.size
        compose.mainClock.advanceTimeBy(1_000)
        println("REPEAT 1.5 s hold pressed $held times")
        assertTrue("a 1.5 s hold should repeat many times, got $held", held > 10)
        assertEquals("letting go stops it, and adds no press", held, keys.size)
        assertTrue(keys.all { it == Key.Up })
    }

    @Test fun keysThatShouldNotRepeatDont() {
        show()
        val esc = compose.onNodeWithText("Esc")
        esc.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_500)
        esc.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        assertTrue("Esc held should press at most once, got $keys", keys.size <= 1 && keys.all { it == Key.Escape })
    }

    @Test fun scrollingTheRowPressesNothing() {
        show()
        compose.onNodeWithContentDescription("Up").performTouchInput { swipeLeft(durationMillis = 600) }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(emptyList<Key>(), keys)
    }
}
