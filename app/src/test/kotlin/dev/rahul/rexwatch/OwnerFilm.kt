package dev.rahul.rexwatch

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.Launch
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.RexConnection
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalScreen
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Films the phone while a second client, standing in for the desktop, takes the terminal at its
 * own width, and then the phone taking it back with Fit to phone. Against the test server only:
 * REX_TEST_URL=http://127.0.0.1:7391 ./gradlew :app:recordRoborazziDebug --tests '*OwnerFilm*'
 * Frames land in build/film/owner/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class OwnerFilm {
    @get:Rule val compose = createComposeRule()

    @Test fun theDesktopTakesTheSizeAndThePhoneTakesItBack() {
        val url = System.getenv("REX_TEST_URL").orEmpty()
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val phone = Rex(RexConnection(url, scope), scope)
        val desk = Rex(RexConnection(url, scope), scope)
        phone.start(); desk.start()
        val pane = runBlocking {
            withTimeout(30_000) { phone.link.first { it is LinkState.Online }; desk.link.first { it is LinkState.Online } }
            phone.create("ownerfilm", Launch("/tmp"))
        }
        suspend fun deskCall(method: String, args: JsonObject) =
            desk.connection.call("com.superlogical.terminal.$method", buildJsonObject { put("session_id", pane.sessionId); put("block_id", pane.id); put("args", args) })
        try {
            runBlocking { withTimeout(10_000) { phone.sessions.first { s -> s?.any { it.id == pane.sessionId } == true } } }
            compose.setContent { RexTheme(dark = true, dynamic = false) { TerminalScreen(phone, pane.sessionId, pane.id, onBack = {}, onPane = {}) } }
            val dir = java.io.File("build/film/owner").apply { deleteRecursively(); mkdirs() }
            var n = 0
            fun wait(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) } }
            fun shoot(name: String) = compose.onRoot().captureRoboImage("${dir.path}/%02d-$name.png".format(n++))

            wait(3_000)
            // Something wide enough to show where the edge is.
            runBlocking { deskCall("write", buildJsonObject { put("data", "clear; for i in 1 2 3 4 5 6; do printf 'row %s %0170d|\\n' \$i 0; done\r") }) }
            wait(1_500); shoot("phone-sized")

            runBlocking {
                desk.connection.call("session.attach", buildJsonObject { put("session_id", pane.sessionId) })
                desk.connection.call("session.own_block", buildJsonObject { put("session_id", pane.sessionId); putJsonArray("block_ids") { add(pane.id) }; put("mode", "take") })
                deskCall("resize", buildJsonObject { put("columns", 200); put("rows", 50) })
            }
            wait(2_500); shoot("desktop-took-it")

            compose.onNodeWithText("Fit to phone").performClick()
            wait(2_500); shoot("fit-to-phone")
        } finally {
            runBlocking { runCatching { phone.delete(pane.sessionId) } }
            phone.connection.stop(); desk.connection.stop(); scope.cancel()
        }
    }
}
