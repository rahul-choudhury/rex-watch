package dev.rahul.rexwatch

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.ScreenParser
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalContent
import kotlinx.coroutines.delay
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Frames from switching tabs one way and back: the terminal must move towards the tab picked, the bars stay put. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class TabSwitchFilm {
    @get:Rule val compose = createComposeRule()

    @Test fun switchingTabsMovesTowardsTheTabPicked() {
        val blog = Sample.sessions.first { it.panes.size > 1 }
        val (left, right) = blog.panes
        val screens = mapOf(
            left.id to ScreenParser.parse((1..40).joinToString("\r\n") { "pi line $it" }, 40),
            right.id to ScreenParser.parse((1..40).joinToString("\r\n") { "                    zsh line $it" }, 40),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            RexTheme(dark = true, dynamic = false) {
                var on by remember { mutableStateOf(left.id) }
                LaunchedEffect(Unit) { delay(1_000); on = right.id; delay(2_000); on = left.id }
                TerminalContent(blog, on, screens.getValue(on), LinkState.Online, closed = false, draft = "", seen = screens)
            }
        }
        var n = 0
        fun shoot() = compose.onRoot().captureRoboImage("build/film/tabs/f%02d.png".format(n++))
        var now = 0L
        fun at(t: Long) { compose.mainClock.advanceTimeBy(t - now); now = t; shoot() }
        at(900)
        // Left to right, then right to left, each caught early, midway and settled.
        for (start in listOf(1_000L, 3_000L)) { at(start + 60); at(start + 150); at(start + 1_400) }
    }
}
