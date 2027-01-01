package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.parallel.ResourceLock
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/** When a result stops being news. */
class SeenTest {
    private fun status(a: Activity, at: String = "2027-01-01T05:00:00Z", id: String = "") = ProgramStatus(id, a, "claude-code", null, null, null, null, at)
    private fun pane(vararg s: ProgramStatus) = Pane("block:1", "session:1", "shell", statuses = s.associateBy { it.id })
    private fun session(p: Pane) = Session("session:1", "one", listOf(Tab("window:1", "", listOf(p))))

    @Test fun lookingSettlesWhatIsOverAndNothingElse() {
        for (a in Activity.entries) {
            val after = Seen().look(pane(status(a))).activity
            assertEquals(if (a == Activity.Finished || a == Activity.Failed) Activity.Idle else a, after, "$a")
        }
    }

    @Test fun aNewResultIsNewsAgain() {
        val seen = Seen()
        val looked = seen.look(pane(status(Activity.Finished))).status!!
        val working = seen.arrived("block:1", looked, status(Activity.Working, "2027-01-01T05:01:00Z"))
        assertEquals(Activity.Working, working.activity)
        assertEquals(Activity.Finished, seen.arrived("block:1", working, status(Activity.Finished, "2027-01-01T05:02:00Z")).activity)
    }

    @Test fun theSameResultReportedAgainIsNot() {
        val seen = Seen()
        val looked = seen.look(pane(status(Activity.Finished))).status!!
        assertEquals(Activity.Idle, seen.arrived("block:1", looked, status(Activity.Finished, "2027-01-01T05:01:00Z")).activity)
    }

    @Test fun itIsRememberedInAnyTimeZoneAndForgottenWhenGone() {
        var saved = emptySet<String>()
        Seen { saved = it }.look(pane(status(Activity.Finished)))
        val later = Seen(saved) { saved = it }
        assertEquals(Activity.Idle, later.applyTo(session(pane(status(Activity.Finished, "2027-01-01T10:30:00+05:30")))).activity)
        later.prune(listOf(session(pane(status(Activity.Finished)))))
        assertEquals(1, saved.size)
        later.prune(emptyList())
        assertEquals(0, saved.size)
    }

    private val url = System.getenv("REX_TEST_URL").orEmpty()

    private suspend fun connected(seen: Seen, block: suspend CoroutineScope.(Rex) -> Unit) = coroutineScope {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rex = Rex(RexConnection(url, scope), scope, seen)
        try { rex.start(); withTimeout(30.seconds) { rex.sessions.first { it != null } }; block(rex) } finally { rex.connection.stop(); scope.cancel() }
    }
    private suspend fun Rex.reaches(label: String, a: Activity) = try {
        withTimeout(15.seconds) { sessions.first { all -> all!!.firstOrNull { it.label == label }?.activity == a } }
    } catch (_: TimeoutCancellationException) { fail("$label is ${sessions.value?.firstOrNull { it.label == label }?.activity}, not $a") }

    /** Opens the pane as the terminal screen does, until it has something to show. */
    private suspend fun CoroutineScope.open(rex: Rex, pane: Pane, during: suspend () -> Unit = {}) {
        val live = LivePane(rex, pane.sessionId, pane.id).apply { fit(46, 40) }
        val job = launch { live.run() }
        withTimeout(15.seconds) { live.screen.first { it !== Screen.Empty } }
        during()
        job.cancelAndJoin()
    }

    /** A program that reports as agents do, so each step is certain. */
    @Test fun aServersOwnReports() {
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        runBlocking {
            var saved = emptySet<String>()
            connected(Seen { saved = it }) { rex ->
                fun say(state: String) = "printf '\\033]7501;state=$state:app=fake\\033\\\\'"
                val pane = rex.create("seen", Launch("/tmp", "${say("done")}; read x; ${say("working")}; sleep 1; ${say("done")}; read x; ${say("error")}; read x"))
                try {
                    rex.reaches("seen", Activity.Finished)
                    open(rex, pane) { assertEquals(Activity.Finished, rex.sessions.value!!.first { it.label == "seen" }.activity, "still finished while being looked at") }
                    rex.reaches("seen", Activity.Idle)
                    // The server's own copy, read again, says done: that is the result already seen.
                    rex.load()
                    rex.reaches("seen", Activity.Idle)
                    connected(Seen(saved)) { again -> again.reaches("seen", Activity.Idle) }
                    connected(Seen()) { other -> other.reaches("seen", Activity.Finished) }
                    rex.terminal(pane.sessionId, pane.id, "write", kotlinx.serialization.json.buildJsonObject { put("data", kotlinx.serialization.json.JsonPrimitive("\r")) })
                    rex.reaches("seen", Activity.Working)
                    rex.reaches("seen", Activity.Finished)
                    rex.terminal(pane.sessionId, pane.id, "write", kotlinx.serialization.json.buildJsonObject { put("data", kotlinx.serialization.json.JsonPrimitive("\r")) })
                    rex.reaches("seen", Activity.Failed)
                    open(rex, pane)
                    rex.reaches("seen", Activity.Idle)
                } finally { rex.delete(pane.sessionId) }
            }
        }
    }

    /**
     * The same, with real agents that have each just finished a task:
     * REX_TEST_DONE_SESSIONS=claudetest,codextest,pitest. Types nothing.
     */
    @ResourceLock("agents")
    @Test fun everyAgentBehavesTheSame() {
        val labels = System.getenv("REX_TEST_DONE_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(url.startsWith("http://127.0.0.1:") && labels.isNotEmpty())
        runBlocking {
            connected(Seen()) { rex ->
                for (label in labels) {
                    rex.reaches(label, Activity.Finished)
                    open(rex, rex.sessions.value!!.first { it.label == label }.panes.first())
                    rex.reaches(label, Activity.Idle)
                }
            }
        }
    }
}
