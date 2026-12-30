package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/** Runs only with REX_TEST_URL set, and only against a server on this machine. */
class LiveServerTest {
    private val url = System.getenv("REX_TEST_URL").orEmpty()

    private fun live(block: suspend CoroutineScope.(Rex) -> Unit) {
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start()
                withTimeout(30.seconds) { rex.link.first { it is LinkState.Online }; block(rex) }
            } finally { rex.connection.stop(); scope.cancel() }
        }
    }

    private suspend fun Rex.until(what: (List<Session>) -> Boolean) = withTimeout(8.seconds) { sessions.first { it != null && what(it) }!! }

    @Test fun createRenameDelete() = live { rex ->
        val pane = rex.create("one", Launch("/tmp"))
        rex.until { l -> l.any { it.id == pane.sessionId && it.label == "one" } }
        rex.rename(pane.sessionId, "two")
        rex.until { l -> l.any { it.id == pane.sessionId && it.label == "two" } }
        rex.addTab(pane.sessionId, Launch(null))
        rex.until { l -> l.first { it.id == pane.sessionId }.tabs.size == 2 }
        rex.delete(pane.sessionId)
        rex.until { l -> l.none { it.id == pane.sessionId } }
    }

    @Test fun deleteCanBeUndone() = live { rex ->
        val pane = rex.create("oops", Launch("/tmp"))
        rex.delete(pane.sessionId)
        assertTrue(rex.sessions.value!!.none { it.id == pane.sessionId })
        rex.undoClose()
        rex.until { l -> l.any { it.label == "oops" && it.panes.any { p -> p.id == pane.id } } }
        rex.delete(rex.sessions.value!!.first { it.label == "oops" }.id)
    }

    @Test fun typeAndSeeItAtPhoneSize() = live { rex ->
        val pane = rex.create("term", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(48, 30)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        live.submit("printf '\\033[31mred\\033[0m %s\\n' \"$(tput cols)\"")
        val s = withTimeout(10.seconds) { live.screen.first { s -> s.lines.indices.any { s.lineText(it).startsWith("red 48") } } }
        val line = s.lines.first { l -> l.joinToString("") { it.text }.startsWith("red 48") }
        assertNotNull(line[0].style.fg)
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun longScrollbackKeepsTheEnd() = live { rex ->
        val pane = rex.create("long", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(60, 30)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        live.submit("seq -f 'line number %.0f of many' 1 30000; echo fin")
        val s = withTimeout(20.seconds) { live.screen.first { s -> s.lines.indices.any { s.lineText(it).trim() == "fin" } } }
        assertTrue(s.lines.size > 500, "kept ${s.lines.size}")
        val at = s.cursorLine!!
        assertTrue(at in s.lines.indices && at > s.lines.size - 31, "cursor $at of ${s.lines.size}")
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun swipesScrollAProgramThatKeepsItsOwnHistory() = live { rex ->
        val pane = rex.create("wheel", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(60, 20)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        live.submit("seq -f 'row %.0f' 1 500 | less --mouse")
        fun Screen.top() = lines.indices.map { lineText(it).trim() }.first { it.isNotEmpty() }
        withTimeout(10.seconds) { live.screen.first { it.wheelScrolls && it.top() == "row 1" } }
        live.wheel(6)
        withTimeout(10.seconds) { live.screen.first { it.top() != "row 1" } }
        live.wheel(-50)
        withTimeout(10.seconds) { live.screen.first { it.top() == "row 1" } }
        live.type("q")
        withTimeout(10.seconds) { live.screen.first { !it.wheelScrolls } }
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun agentStatusAndAlerts() = live { rex ->
        // Stands in for an agent: works, then waits for permission, then quits to a shell.
        val alert = async(start = CoroutineStart.UNDISPATCHED) { rex.alerts.first() }
        val pane = rex.create("agent", Launch("/tmp", "sleep 1; printf '\\033]7501;state=working:app=fake\\033\\\\'; sleep 1; printf '\\033]7501;state=blocked:app=fake:kind=permission\\033\\\\'; sleep 4"))
        rex.until { l -> l.flatMap { it.panes }.any { it.id == pane.id && it.activity == Activity.Working } }
        val a = withTimeout(8.seconds) { alert.await() }
        assertEquals(pane.id, a.paneId); assertEquals(Activity.Blocked, a.status.activity); assertEquals("permission", a.status.waitingFor)
        delay(5_000)
        assertTrue(rex.sessions.value!!.any { it.id == pane.sessionId }, "the pane survives the agent")
        rex.delete(pane.sessionId)
    }

    @Test fun projectFolders() = live { rex ->
        val pane = rex.create("dirs", Launch("/tmp"))
        assertTrue("/usr/bin" in rex.projects(listOf("/usr", "/does-not-exist")))
        rex.delete(pane.sessionId)
    }
}
