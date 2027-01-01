package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.parallel.ResourceLock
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
@ResourceLock("agents") // Two tests typing into one agent would garble each other.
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
                    // Under the first row, where Codex and Claude pin the prompt being read.
                    suspend fun top() = live.screen.value.let { s -> s.lines.indices.map { s.lineText(it).trim() }.filter { it.isNotEmpty() }.drop(1).take(5) }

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

    /** New tab, as the phone does it: each agent, in the folder of the pane on show, really starts. */
    @Test fun newTabStartsEachAgent() {
        assumeTrue(url.startsWith("http://127.0.0.1:") && labels.isNotEmpty())
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start()
                withTimeout(30.seconds) { rex.link.first { it is LinkState.Online } }
                val session = withTimeout(10.seconds) { rex.sessions.first { it != null }!! }.first { it.label == labels.first() }
                val folder = session.panes.first().cwd
                val failures = ArrayList<String>()
                // Each agent draws its name once it has started. Rex names the wrapper that starts it,
                // sh, as the foreground program, so the screen is what shows the agent is there.
                val marks = mapOf("claude" to "Claude Code", "codex" to "Codex", "pi" to "Pi ")
                for ((agent, mark) in marks) {
                    val pane = rex.addTab(session.id, Launch(folder, agent))
                    suspend fun text() = rex.terminal(session.id, pane.id, "format", buildJsonObject { put("format", "text") })["content"]!!.jsonPrimitive.content
                    val drawn = withTimeoutOrNull(30.seconds) { while (mark !in text()) delay(500); true } ?: false
                    val seen = rex.sessions.value?.firstOrNull { it.id == session.id }?.panes?.firstOrNull { it.id == pane.id }
                    println("NEWTAB $agent drawn=$drawn cwd=${seen?.cwd}")
                    if (!drawn) failures += "$agent: never drew '$mark' in the new tab"
                    else if (seen?.cwd != folder) failures += "$agent: started in ${seen?.cwd}, not $folder"
                    rex.sessions.value?.firstOrNull { it.id == session.id }?.tabs?.firstOrNull { t -> t.panes.any { it.id == pane.id } }
                        ?.let { rex.closeTab(session.id, it.id) }
                }
                assertTrue(failures.isEmpty(), failures.joinToString("; "))
            } finally { rex.connection.stop(); scope.cancel() }
        }
    }
}
