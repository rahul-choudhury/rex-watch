package dev.rahul.rexwatch

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.RexConnection
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalScreen
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Films the real terminal screen scrolling a real agent on the test server, so how it looks while
 * moving can be checked here before a build goes to the phone. Gated, like the other live tests:
 * REX_TEST_URL=http://127.0.0.1:7391 REX_FILM_SESSION=claudetest ./gradlew :app:testDebugUnitTest --tests '*FilmTest*'
 * Frames land in build/film/<session>/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class FilmTest {
    @get:Rule val compose = createComposeRule()

    @Test fun filmAScroll() {
        val url = System.getenv("REX_TEST_URL").orEmpty()
        val label = System.getenv("REX_FILM_SESSION").orEmpty()
        assumeTrue(url.startsWith("http://127.0.0.1:") && label.isNotEmpty())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rex = Rex(RexConnection(url, scope), scope)
        rex.start()
        val session = runBlocking { withTimeout(30_000) { rex.link.first { it is LinkState.Online }; rex.sessions.first { s -> s?.any { it.label == label } == true }!!.first { it.label == label } } }
        compose.setContent { RexTheme(dark = true, dynamic = false) { TerminalScreen(rex, session.id, session.panes.first().id, onBack = {}, onPane = {}) } }
        val dir = java.io.File("build/film/$label").apply { deleteRecursively(); mkdirs() }
        var frame = 0
        fun wait(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) } }
        fun shoot() { compose.onRoot().captureRoboImage("${dir.path}/f%03d.png".format(frame++)) }
        // Let it connect, size the terminal to this screen, and settle.
        wait(4_000); shoot()
        // A slow drag down through the history, in small steps, filming as it goes.
        val start = Offset(600f, 900f)
        compose.onRoot().performTouchInput { down(start) }
        repeat(24) { i ->
            compose.onRoot().performTouchInput { moveTo(start + Offset(0f, 30f * (i + 1))) }
            wait(40)
            if (i % 3 == 2) shoot()
        }
        compose.onRoot().performTouchInput { up() }
        wait(1_500); shoot()
        // Then a quick flick back up towards the end.
        compose.onRoot().performTouchInput { swipeUp(startY = 1_600f, endY = 700f, durationMillis = 120) }
        repeat(6) { wait(120); shoot() }
        wait(2_000); shoot()
        rex.connection.stop(); scope.cancel()
    }
}
