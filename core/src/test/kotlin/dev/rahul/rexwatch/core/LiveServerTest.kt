package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.parallel.ResourceLock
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
        // As the phone's New tab does: a program, in the folder of the pane on show.
        val added = rex.addTab(pane.sessionId, Launch("/tmp", "echo new-tab-ran; sleep 30"))
        rex.until { l -> l.first { it.id == pane.sessionId }.tabs.size == 2 }
        rex.until { l -> l.first { it.id == pane.sessionId }.panes.any { it.id == added.id && it.cwd == "/tmp" } }
        val tab = LivePane(rex, pane.sessionId, added.id).apply { fit(48, 20) }
        val job = launch { tab.run() }
        withTimeout(10.seconds) { tab.screen.first { s -> s.lines.indices.any { s.lineText(it).startsWith("new-tab-ran") } } }
        job.cancelAndJoin()
        rex.delete(pane.sessionId)
        rex.until { l -> l.none { it.id == pane.sessionId } }
    }

    /** As the phone does it: close from the pane on show, move to the one beside it, then undo. */
    @Test fun closeTabCanBeUndone() = live { rex ->
        val first = rex.create("tabs", Launch("/tmp"))
        val second = rex.addTab(first.sessionId, Launch("/tmp"))
        val showing = LivePane(rex, first.sessionId, second.id).apply { fit(48, 20) }
        val job = launch { try { showing.run() } catch (_: RexException) {} }  // its stream ends as the tab closes
        withTimeout(10.seconds) { showing.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        val tab = rex.sessions.value!!.first { it.id == first.sessionId }.tabs.first { t -> t.panes.any { it.id == second.id } }
        showing.keepAttached()
        rex.closeTab(first.sessionId, tab.id)
        job.cancelAndJoin()
        rex.until { l -> l.first { it.id == first.sessionId }.tabs.size == 1 }
        val next = LivePane(rex, first.sessionId, first.id).apply { fit(48, 20) }
        val nextJob = launch { next.run() }
        withTimeout(10.seconds) { next.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        rex.undoClose()
        rex.until { l -> l.first { it.id == first.sessionId }.panes.any { it.id == second.id } }
        nextJob.cancelAndJoin()
        rex.delete(first.sessionId)
    }

    /** As when the phone leaves the app and returns at once, over and over: the last start wins. */
    @Test fun stoppingAndStartingQuicklyEndsOnline() = live { rex ->
        repeat(20) { rex.stop(); delay(it * 3L); rex.start(); delay(it * 5L) }
        withTimeout(10.seconds) { rex.link.first { it is LinkState.Online } }
        delay(500)
        assertEquals(LinkState.Online, rex.link.value)
    }

    /** A network going away can leave a connection that looks open. Here a relay goes silent, then is replaced. */
    @Test fun aDeadConnectionIsFoundAndReplaced() {
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        val relay = Relay(url.substringAfterLast(':').trimEnd('/').toInt())
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection("http://127.0.0.1:${relay.port}", scope), scope)
            try {
                rex.start()
                withTimeout(10.seconds) { rex.link.first { it is LinkState.Online } }
                rex.connection.check(); delay(1_000)
                assertEquals(LinkState.Online, rex.link.value, "a working connection was dropped")
                relay.silent = true
                rex.connection.check()
                withTimeout(7.seconds) { rex.link.first { it is LinkState.Offline } }
                relay.silent = false
                rex.connection.retryNow()
                withTimeout(20.seconds) { rex.link.first { it is LinkState.Online } }
            } finally { rex.stop(); scope.cancel(); relay.close() }
        }
    }

    /** Passes bytes on to the test server, or swallows them while [silent]. */
    private class Relay(private val to: Int) {
        private val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port get() = server.localPort
        @Volatile var silent = false
        init {
            daemon { while (true) { val a = server.accept(); val b = java.net.Socket("127.0.0.1", to); daemon { pipe(a, b) }; daemon { pipe(b, a) } } }
        }
        private fun daemon(block: () -> Unit) { Thread { try { block() } catch (_: java.io.IOException) {} }.apply { isDaemon = true }.start() }
        private fun pipe(from: java.net.Socket, to: java.net.Socket) = from.use { to.use {
            val buffer = ByteArray(8192)
            while (true) { val n = from.getInputStream().read(buffer); if (n < 0) break; if (!silent) to.getOutputStream().write(buffer, 0, n) }
        } }
        fun close() = server.close()
    }

    /** A server here that reads until the other side is done, then answers with what it got, reversed. */
    private fun reverser(): java.net.ServerSocket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).also { server ->
        Thread {
            while (!server.isClosed) {
                val c = try { server.accept() } catch (_: java.io.IOException) { break }
                Thread { c.use { val got = it.getInputStream().readBytes(); it.getOutputStream().write(got.reversedArray()); it.shutdownOutput() } }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    /** Through a forward and back: 2 MiB each way, with each side saying when it is done. */
    @Test fun forwardCarriesBytesBothWays() = live { rex ->
        val target = reverser()
        val pane = rex.create("fwd", Launch("/tmp"))
        try {
            val f = rex.forwards.open(pane.sessionId, "127.0.0.1", target.localPort)
            val sent = ByteArray(2 shl 20).also { java.util.Random(7).nextBytes(it) }
            repeat(3) {
                val back = withContext(Dispatchers.IO) {
                    java.net.Socket("127.0.0.1", f.localPort).use { s ->
                        Thread { s.getOutputStream().write(sent); s.shutdownOutput() }.start()
                        s.getInputStream().readBytes()
                    }
                }
                assertContentEquals(sent.reversedArray(), back)
            }
            val listed = rex.forwards.all().single { it.id == f.id }
            assertTrue(listed.mine && listed.dial)
            assertEquals("127.0.0.1:${target.localPort}", listed.target)
            assertEquals("127.0.0.1:${f.localPort}", listed.listen)

            // Opening and leaving a terminal in the same session must not take the forward away.
            val term = LivePane(rex, pane.sessionId, pane.id).apply { fit(48, 20) }
            val job = launch { term.run() }
            withTimeout(10.seconds) { term.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
            job.cancelAndJoin()
            val again = withContext(Dispatchers.IO) {
                java.net.Socket("127.0.0.1", f.localPort).use { s -> s.getOutputStream().write("abc".toByteArray()); s.shutdownOutput(); s.getInputStream().readBytes() }
            }
            assertEquals("cba", String(again))
            assertTrue(rex.forwards.all().single { it.id == f.id }.mine)

            rex.forwards.close(f.sessionId, f.id)
            assertTrue(rex.forwards.local.value.none { it.id == f.id })
            assertTrue(rex.forwards.all().none { it.id == f.id })
            assertFails { java.net.Socket("127.0.0.1", f.localPort).close() }
        } finally { target.close(); rex.delete(pane.sessionId) }
    }

    /** A port a program in a terminal listens on shows up, ready to forward. */
    @Test fun findsListeningPorts() = live { rex ->
        val port = java.net.ServerSocket(0).use { it.localPort }
        val pane = rex.create("ports", Launch("/tmp", "python3 -m http.server $port --bind 127.0.0.1"))
        try {
            rex.until { l -> l.any { it.id == pane.sessionId } }
            val found = withTimeout(20.seconds) {
                var hit: OpenPort? = null
                while (hit == null) { hit = rex.forwards.openPorts().firstOrNull { it.port == port }; if (hit == null) delay(500) }
                hit
            }
            assertEquals(pane.sessionId, found.sessionId)
            assertEquals("127.0.0.1", found.address)
            val f = rex.forwards.open(found.sessionId, found.address, found.port)
            val page = withContext(Dispatchers.IO) { java.net.URL(f.url + "/").readText() }
            assertTrue("Directory listing" in page, page.take(200))
            rex.forwards.close(f.sessionId, f.id)
        } finally { rex.delete(pane.sessionId) }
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

    /** Each keystroke reads only the newest output; the long history comes when scrolling back. */
    @Test fun shellReadsStaySmallUntilScrollingBack() = live { rex ->
        val pane = rex.create("small", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(60, 30)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        live.submit("seq -f 'line number %.0f of many' 1 30000; echo fin")
        withTimeout(20.seconds) { live.screen.first { s -> s.lines.indices.any { s.lineText(it).trim() == "fin" } } }
        // A keystroke, as when typing the next command: its read must be the small one.
        live.type("e")
        // Only the text before the cursor: a shell may suggest the rest of a command after it.
        val typed = withTimeout(10.seconds) { live.screen.first { s -> s.cursorLine?.let { s.lineText(it).take(s.cursorColumn ?: 0).trimEnd().endsWith("e") } == true } }
        val small = live.lastReadBytes.get()
        println("READ live: ${typed.lines.size} lines, $small bytes")
        assertTrue(small < LivePane.LIVE_BYTES + LivePane.HEAD_BYTES + 2_000, "a live read took $small bytes")
        assertTrue(typed.lines.size >= 30, "a live read must still fill the screen, got ${typed.lines.size} lines")

        live.wantHistory(true)
        val long = withTimeout(10.seconds) { live.screen.first { it.lines.size > typed.lines.size * 3 } }
        println("READ history: ${long.lines.size} lines, ${live.lastReadBytes.get()} bytes")
        val at = long.cursorLine!!
        assertTrue(at > long.lines.size - 31, "cursor $at of ${long.lines.size}")

        live.wantHistory(false)
        live.press(Key.Backspace)
        withTimeout(10.seconds) { live.screen.first { it.lines.size < long.lines.size / 2 } }
        assertTrue(live.lastReadBytes.get() < LivePane.LIVE_BYTES + LivePane.HEAD_BYTES + 2_000)
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun swipesScrollAProgramThatKeepsItsOwnHistory() = live { rex ->
        val pane = rex.create("wheel", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(60, 20)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.screen.first { it.lines.any { l -> l.isNotEmpty() } } }
        live.submit("seq -f 'row %.0f' 1 500 | less --mouse")
        // Blank for a moment while less takes over the screen.
        fun Screen.top() = lines.indices.map { lineText(it).trim() }.firstOrNull { it.isNotEmpty() }
        withTimeout(10.seconds) { live.screen.first { it.wheelScrolls && it.top() == "row 1" } }
        live.wheel(6)
        withTimeout(10.seconds) { live.screen.first { it.top() != "row 1" } }
        live.wheel(-50)
        withTimeout(10.seconds) { live.screen.first { it.top() == "row 1" } }
        live.type("q")
        withTimeout(10.seconds) { live.screen.first { !it.wheelScrolls } }
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun anotherClientTakingTheSizeIsFollowedNotFought() = live { rex ->
        val pane = rex.create("owners", Launch("/tmp"))
        val live = LivePane(rex, pane.sessionId, pane.id); live.fit(46, 30)
        val job = launch { live.run() }
        withTimeout(10.seconds) { live.columns.first { it == 46 } }
        assertFalse(live.sizedElsewhere.value, "the phone took the size on opening")

        // A second client, standing in for the desktop, takes the terminal and sizes it for itself.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val desk = Rex(RexConnection(url, scope), scope)
        try {
            desk.start()
            withTimeout(30.seconds) { desk.link.first { it is LinkState.Online } }
            desk.connection.call("session.attach", buildJsonObject { put("session_id", pane.sessionId) })
            desk.connection.call("session.own_block", buildJsonObject {
                put("session_id", pane.sessionId); putJsonArray("block_ids") { add(pane.id) }; put("mode", "take")
            })
            desk.terminal(pane.sessionId, pane.id, "resize", buildJsonObject { put("columns", 200); put("rows", 50) })
            withTimeout(10.seconds) { live.sizedElsewhere.first { it } }
            withTimeout(10.seconds) { live.columns.first { it == 200 } }
            // Left alone, the phone doesn't take it back.
            delay(1_500)
            assertEquals(200, live.columns.value, "the phone must not fight the desktop for the size")

            live.fitHere()
            withTimeout(10.seconds) { live.sizedElsewhere.first { !it } }
            withTimeout(10.seconds) { live.columns.first { it == 46 } }
        } finally { desk.connection.stop(); scope.cancel() }
        job.cancelAndJoin(); rex.delete(pane.sessionId)
    }

    @Test fun agentStatusAndAlerts() = live { rex ->
        // Stands in for an agent: works, then waits for permission, then quits to a shell.
        val alert = async(start = CoroutineStart.UNDISPATCHED) { rex.alerts.first { it.sessionLabel == "agent" } }
        val pane = rex.create("agent", Launch("/tmp", "sleep 1; printf '\\033]7501;state=working:app=fake\\033\\\\'; sleep 1; printf '\\033]7501;state=blocked:app=fake:kind=permission\\033\\\\'; sleep 4"))
        rex.until { l -> l.flatMap { it.panes }.any { it.id == pane.id && it.activity == Activity.Working } }
        val a = withTimeout(8.seconds) { alert.await() }
        assertEquals(pane.id, a.paneId); assertEquals(Activity.Blocked, a.status.activity); assertEquals("permission", a.status.waitingFor)
        delay(5_000)
        assertTrue(rex.sessions.value!!.any { it.id == pane.sessionId }, "the pane survives the agent")
        rex.delete(pane.sessionId)
    }

    /** The connection drops, agents carry on, and it comes back: what needs the person by then is said once, and nothing else is. */
    @Test fun whatHappenedWhileAwayIsNews() = live { rex ->
        val go = java.nio.file.Files.createTempDirectory("away").resolve("go").toFile()
        fun say(state: String) = "printf '\\033]7501;state=$state:app=fake\\033\\\\'"
        val blocked = "blocked:kind=permission"
        // Each agent's state before the drop, then what it does during it.
        val agents = mapOf(
            "asks" to (listOf("working") to listOf(blocked)), "ends" to (listOf("working") to listOf("done")),
            "asks again" to (listOf(blocked) to listOf("working", blocked)), "ends again" to (listOf("done") to listOf("working", "done")),
            "still asks" to (listOf(blocked) to emptyList()), "answered" to (listOf(blocked) to listOf("working")),
        )
        val made = agents.map { (name, does) ->
            val script = (does.first.map(::say) + "while [ ! -e $go ]; do sleep 0.1; done" + does.second.flatMap { listOf(say(it), "sleep 0.3") } + "sleep 60").joinToString("; ")
            rex.create("away $name", Launch("/tmp", script))
        }
        fun List<Session>.of(name: String) = first { it.label == "away $name" }.panes.first()
        rex.until { l -> agents.all { (name, does) -> l.firstOrNull { it.label == "away $name" }?.panes?.first()?.status?.reported == if (does.first.single() == "working") Activity.Working else if (does.first.single() == "done") Activity.Finished else Activity.Blocked } }
        delay(500) // the alerts for these states come just after them
        val before = rex.sessions.value!!
        val heard = java.util.Collections.synchronizedList(ArrayList<String>())
        val ear = launch(start = CoroutineStart.UNDISPATCHED) { rex.alerts.collect { if (it.sessionLabel.startsWith("away ")) heard += it.sessionLabel.removePrefix("away ") } }
        rex.stop(); delay(300); go.writeText(""); delay(2_500)
        assertEquals(before, rex.sessions.value, "nothing is heard while away")
        rex.start()
        rex.until { l -> l.of("answered").activity == Activity.Working && l.of("asks").activity == Activity.Blocked }
        delay(1_000)
        for (name in agents.keys) println("AWAY $name: ${before.of(name).status?.updatedAt} -> ${rex.sessions.value!!.of(name).status?.updatedAt}")
        assertEquals(listOf("asks", "asks again", "ends", "ends again"), heard.sorted())
        // Another drop, with nothing new in it, is silent.
        rex.stop(); delay(300); rex.start(); withTimeout(10.seconds) { rex.link.first { it is LinkState.Online } }; delay(1_000)
        assertEquals(4, heard.size, "$heard")
        ear.cancelAndJoin(); made.forEach { rex.delete(it.sessionId) }; go.parentFile.deleteRecursively()
    }

    /** Real agents: a drop while they rest says nothing, and a task each finishes during one is said once. Two short model calls each. See [UploadTest.agentsSeeWhatTheyAreSent]. */
    @ResourceLock("agents")
    @Test fun agentsWorkingWhileAway() {
        val labels = System.getenv("REX_TEST_AGENT_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(url.startsWith("http://127.0.0.1:") && labels.isNotEmpty())
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val phone = Rex(RexConnection(url, scope), scope); val desk = Rex(RexConnection(url, scope), scope)
            suspend fun Rex.all(what: String, test: (ProgramStatus?) -> Boolean) = try { withTimeout(90.seconds) { sessions.first { l -> labels.all { n -> test(l?.firstOrNull { it.label == n }?.panes?.first()?.status) } } }
            } catch (_: TimeoutCancellationException) { fail("$what: ${sessions.value?.map { it.label to it.panes.first().status }}") }
            suspend fun task() {
                val was = desk.sessions.value!!.associate { it.label to it.panes.first().status?.updatedAt }
                coroutineScope { for (n in labels) launch { val p = desk.sessions.value!!.first { it.label == n }.panes.first(); LivePane(desk, p.sessionId, p.id).submit("Reply with only the word ok.") } }
                val done = withTimeoutOrNull(60.seconds) { desk.sessions.first { l -> labels.all { n -> l!!.first { it.label == n }.panes.first().status.let { it != null && it.reported == Activity.Finished && it.updatedAt != was[n] } } } }
                if (done == null) fail("not done: " + labels.map { n -> desk.sessions.value!!.first { it.label == n }.panes.first().let { "$n was ${was[n]} now ${it.statuses}\n${desk.terminal(it.sessionId, it.id, "format", buildJsonObject { put("format", "text") }).str("content")?.trimEnd()}" } })
            }
            try {
                phone.start(); desk.start(); phone.all("connecting") { true }; withTimeout(20.seconds) { desk.sessions.first { it != null } }
                task(); phone.all("the first task") { it?.reported == Activity.Finished }
                delay(3_000)
                val heard = java.util.Collections.synchronizedList(ArrayList<String>())
                val ear = scope.launch(start = CoroutineStart.UNDISPATCHED) { phone.alerts.collect { if (it.sessionLabel in labels) heard += it.sessionLabel } }
                phone.stop(); delay(20_000); phone.start(); withTimeout(10.seconds) { phone.link.first { it is LinkState.Online } }; delay(1_500)
                assertEquals(emptyList(), heard.toList(), "resting agents")
                phone.stop(); delay(300); task(); delay(1_500)
                phone.start(); withTimeout(10.seconds) { phone.link.first { it is LinkState.Online } }; delay(1_500)
                assertEquals(labels.sorted(), heard.sorted(), "a task finished during the drop")
                println("AGENTS AWAY $heard"); ear.cancelAndJoin()
            } finally { phone.connection.stop(); desk.connection.stop(); scope.cancel() }
        }
    }

    @Test fun projectFolders() = live { rex ->
        val pane = rex.create("dirs", Launch("/tmp"))
        assertTrue("/usr/bin" in rex.projects(listOf("/usr", "/does-not-exist")))
        rex.delete(pane.sessionId)
    }
}
