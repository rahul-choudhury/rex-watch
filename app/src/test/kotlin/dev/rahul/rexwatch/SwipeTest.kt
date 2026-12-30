package dev.rahul.rexwatch

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertTrue

/** A swipe on a full-screen program turns into wheel notches, in the right direction. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class SwipeTest {
    @get:Rule val compose = createComposeRule()
    private val notches = ArrayList<Int>()

    private fun show() = compose.setContent {
        RexTheme(dynamic = false) {
            TerminalContent(Sample.sessions.first(), Sample.sessions.first().panes.first().id, SampleScreen.fullScreen, LinkState.Online, closed = false, draft = "", onWheel = { notches += it })
        }
    }

    @Test fun swipingDownGoesBack() {
        show()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 300f, durationMillis = 400) }
        compose.mainClock.advanceTimeBy(2_000)
        println("SWIPE down notches=$notches sum=${notches.sum()}")
        assertTrue("a brisk 600 px swipe should gain on the finger's 11 lines, got ${notches.sum()}", notches.sum() < -11)
    }

    @Test fun aSlowDragFollowsTheFinger() {
        show()
        // 600 px over two seconds stays one line per line of travel: lines are 47 px here, and the
        // first 48 px only decide that this is a drag, so 552 px of it count, which is 11 lines.
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 300f, durationMillis = 2_000) }
        compose.mainClock.advanceTimeBy(2_000)
        println("SWIPE slow notches sum=${notches.sum()}")
        assertTrue("a slow 600 px drag should move 11 lines, got ${notches.sum()}", notches.sum() == -11)
    }

    @Test fun aFlickKeepsGoing() {
        show()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 300f, durationMillis = 80) }
        compose.mainClock.advanceTimeBy(3_000)
        println("SWIPE flick notches sum=${notches.sum()}")
        assertTrue("a quick flick should carry on past the finger's 15 lines, got ${notches.sum()}", notches.sum() < -60)
    }

    @Test fun swipingUpGoesForward() {
        show()
        compose.onRoot().performTouchInput { swipeUp(startY = centerY + 300f, endY = centerY - 300f, durationMillis = 400) }
        compose.mainClock.advanceTimeBy(2_000)
        println("SWIPE up notches=$notches sum=${notches.sum()}")
        assertTrue("a 600 px swipe up should go forward several lines, got $notches", notches.sum() > 5)
    }
}
