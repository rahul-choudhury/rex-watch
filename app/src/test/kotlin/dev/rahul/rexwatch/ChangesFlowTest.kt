package dev.rahul.rexwatch

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.Launch
import dev.rahul.rexwatch.ui.RexWatch
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

/** The whole app on a throwaway server: from a terminal to its changes, into a file and back, with the unsent message kept. REX_TEST_URL=http://127.0.0.1:7391 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class ChangesFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun until(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!test()) { check(System.currentTimeMillis() < end) { "never saw: $what" }; compose.mainClock.advanceTimeBy(32); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(16) }
        compose.mainClock.advanceTimeBy(800)
    }
    private fun seen(m: SemanticsMatcher) = compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()

    @Test fun thereAndBack() {
        val url = System.getenv("REX_TEST_URL").orEmpty()
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        val dir = Files.createTempDirectory("flow").toFile()
        fun git(vararg a: String) = check(ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@example.com", *a).directory(dir).start().waitFor() == 0)
        git("init", "-q", "-b", "main"); File(dir, "one.txt").writeText("first\nsecond\n"); git("add", "."); git("commit", "-qm", "Start"); File(dir, "one.txt").writeText("first\nchanged\n")
        val app = ApplicationProvider.getApplicationContext<App>()
        app.connectTo(url)
        val rex = app.rex.value!!
        val io = CoroutineScope(Dispatchers.IO)
        try {
            rex.start()
            val made = io.async { withTimeout(20_000) { rex.sessions.first { it != null } }; rex.create("flow", Launch(dir.path)) }
            until("the session") { made.isCompleted }
            val pane = made.getCompleted()
            compose.mainClock.autoAdvance = false
            app.goTo.value = "pane ${pane.sessionId} ${pane.id}"
            compose.setContent { RexWatch(app) }
            until("the terminal") { seen(hasContentDescription("Changes") and isEnabled()) && seen(hasSetTextAction() and isEnabled()) }
            compose.onNode(hasSetTextAction()).performTextInput("not sent yet")
            compose.mainClock.advanceTimeBy(300)
            compose.onNodeWithContentDescription("Changes").performClick()
            until("the file") { seen(hasText("one.txt")) }
            compose.onRoot().captureRoboImage("build/shots/flow-list.png")
            compose.onNodeWithText("one.txt").performClick()
            until("its lines") { seen(hasContentDescription("Added, line 2: changed")) && seen(hasContentDescription("Removed, line 2: second")) }
            compose.onRoot().captureRoboImage("build/shots/flow-file.png")
            compose.onNodeWithContentDescription("Wrap long lines").assertIsOff().performClick()
            until("wrapping on, and remembered") { seen(hasContentDescription("Wrap long lines") and isOn()) && Settings(app).wrapDiff }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            until("the list again") { seen(hasText("Uncommitted")) && !seen(hasContentDescription("Added, line 2: changed")) }
            compose.onNodeWithText("Last commit").performClick()
            until("the commit's message") { seen(hasText("Start")) }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            until("the terminal, with the message kept") { seen(hasText("not sent yet")) }
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            until("home") { seen(hasText("Sessions")) }
            val gone = io.async { rex.delete(pane.sessionId) }
            until("the session gone") { gone.isCompleted }
        } finally { app.connectTo(""); io.cancel(); dir.deleteRecursively() }
    }
}
