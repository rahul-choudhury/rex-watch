package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/**
 * Real agents, drawn from the terminal stream by the app's own emulator, checked against the
 * screen the server itself keeps. Agents change how they draw from one release to the next, so
 * run this after updating one. On the test server, start each agent in a session, give it some
 * history (`!seq 1 200`), then:
 * REX_TEST_URL=http://127.0.0.1:7391 REX_TEST_AGENT_SESSIONS=claudetest,codextest,pitest ./gradlew :core:test
 * It scrolls, and types a word into the input box and deletes it again; it never presses Enter.
 */
class AgentScrollTest {
    private val url = System.getenv("REX_TEST_URL").orEmpty()
    private val labels = System.getenv("REX_TEST_AGENT_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }

    @Test fun theEmulatorKeepsUpWithEachAgent() {
        assumeTrue(url.startsWith("http://127.0.0.1:") && labels.isNotEmpty())
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start()
                withTimeout(30.seconds) { rex.link.first { it is LinkState.Online } }
                val sessions = withTimeout(10.seconds) { rex.sessions.first { it != null }!! }
                val failures = ArrayList<String>()
                for (label in labels) {
                    val session = sessions.firstOrNull { it.label == label } ?: run { failures += "$label: no such session"; continue }
                    val pane = session.panes.first()
                    val live = LivePane(rex, session.id, pane.id)
                    val job = launch { live.run() }
                    live.fit(46, 40)
                    try {
                        withTimeout(15.seconds) { while (!live.streaming) delay(50) }
                    } catch (e: TimeoutCancellationException) { failures += "$label: never drawn from the stream"; job.cancelAndJoin(); continue }

                    suspend fun serverText() = rex.terminal(session.id, pane.id, "format", buildJsonObject { put("format", "text") })["content"]!!
                        .jsonPrimitive.content.split("\n").map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
                    // Wait for quiet, then the emulator's screen must be the server's, row for row.
                    suspend fun same(step: String) {
                        val checksBefore = live.checks.get()
                        withTimeout(10.seconds) { while (live.checks.get() == checksBefore) delay(50) }
                        val mine = live.emulatorText()!!.split("\n").map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
                        val theirs = serverText()
                        if (mine != theirs) {
                            val i = mine.indices.firstOrNull { mine.getOrNull(it) != theirs.getOrNull(it) } ?: mine.size
                            failures += "$label after $step: row $i is '${mine.getOrNull(i)}', the server has '${theirs.getOrNull(i)}'"
                        }
                    }
                    suspend fun top() = live.screen.value.let { s -> s.lines.indices.map { s.lineText(it).trim() }.firstOrNull { it.isNotEmpty() } }

                    val start = top()
                    live.wheel(-8); same("8 back")
                    val back = top()
                    live.wheel(-20); same("20 more back")
                    live.wheel(5); same("5 forward")
                    live.wheel(500); same("back to the end")
                    live.type("hello"); same("typing")
                    repeat(5) { live.press(Key.Backspace) }; same("deleting")
                    println("AGENT $label moved=${back != start} checks=${live.checks.get()} corrections=${live.corrections.get()}")
                    if (back == start) failures += "$label: the wheel didn't move it"
                    if (live.corrections.get() > 0) failures += "$label: the emulator needed ${live.corrections.get()} correction(s)"
                    job.cancelAndJoin()
                }
                assertTrue(failures.isEmpty(), failures.joinToString("; "))
            } finally { rex.connection.stop(); scope.cancel() }
        }
    }
}
