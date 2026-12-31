package dev.rahul.rexwatch

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.ScreenParser
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Scrolling back through a shell asks for its long history, and the person's place survives its arrival. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class HistoryTest {
    @get:Rule val compose = createComposeRule()

    private fun shell(from: Int) = ScreenParser.parse((from..400).joinToString("\r\n") { "line $it" } + "\r\n$ ", 30)

    @Test fun historyArrivesAboveWithoutMovingTheView() {
        val asked = ArrayList<Boolean>()
        var screen by mutableStateOf(shell(300))   // the newest hundred lines, as a live read has them
        compose.setContent {
            RexTheme(dynamic = false) {
                TerminalContent(Sample.sessions[5], Sample.sessions[5].panes.first().id, screen, LinkState.Online, closed = false, draft = "", onHistory = { asked += it })
            }
        }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f, durationMillis = 600) }
        compose.waitForIdle()
        assertEquals("scrolling back asks for the history", true, asked.lastOrNull())
        compose.onRoot().captureRoboImage("build/shots/history-before.png")
        screen = shell(1)                          // the long read arrives: 299 more lines above
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/shots/history-after.png")
    }
}
