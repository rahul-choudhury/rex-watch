package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.File
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class UploadTest {
    private val url = System.getenv("REX_TEST_URL").orEmpty()

    private fun live(block: suspend CoroutineScope.(Rex) -> Unit) {
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start()
                withTimeout(170.seconds) { rex.link.first { it is LinkState.Online }; block(rex) }
            } finally { rex.connection.stop(); scope.cancel() }
        }
    }
    private suspend fun Rex.text(p: Pane) = terminal(p.sessionId, p.id, "format", buildJsonObject { put("format", "text") })["content"]!!.jsonPrimitive.content
    private fun temp(bytes: Int) = File.createTempFile("upload", ".bin").apply { deleteOnExit(); writeBytes(ByteArray(bytes) { (it * 31 + it / 256).toByte() }) }

    /** A terminal that prints what is typed into it, each line once Return is pressed. */
    private suspend fun Rex.typedInto(p: Pane) = text(p).replace("\n", "")

    @Test fun filesArriveWholeAndTheirPathsAreTypedInOrder() = live { rex ->
        val pane = rex.create("upload", Launch("/tmp", "stty -echo; echo ready; while read -r line; do eval \"set -- \$line\"; for f in \"\$@\"; do cksum < \"\$f\"; basename \"\$f\"; done; echo end; done"))
        withTimeout(10.seconds) { while ("ready" !in rex.text(pane)) delay(50) }
        val big = temp(3_000_000); val empty = temp(0)
        val seen = ArrayList<Long>()
        rex.upload(pane.sessionId, pane.id, listOf(Outgoing("it's a photo.png", big), Outgoing("notes.txt", empty))) { synchronized(seen) { seen += it } }
        rex.terminal(pane.sessionId, pane.id, "write", buildJsonObject { put("data", "\r") })
        withTimeout(10.seconds) { while ("end" !in rex.text(pane)) delay(50) }
        val shown = rex.text(pane).lines().map { it.trim() }.filter { it.isNotEmpty() }
        fun sum(f: File) = ProcessBuilder("cksum").redirectInput(f).start().inputStream.bufferedReader().readText().trim()
        assertEquals(listOf("ready", sum(big), "it's a photo.png", sum(empty), "notes.txt", "end"), shown)
        assertEquals(3_000_000, seen.last()); assertEquals(seen.sorted(), seen, "progress only goes forward")
        rex.delete(pane.sessionId)
    }

    @Test fun cancellingTypesNothing() = live { rex ->
        val pane = rex.create("cancel", Launch("/tmp", "cat"))
        val job = launch(Dispatchers.Default) {
            rex.upload(pane.sessionId, pane.id, listOf(Outgoing("first.txt", temp(5)), Outgoing("big.bin", temp(60_000_000)))) { if (it > 1_000_000) cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        delay(1_000)
        assertEquals("", rex.typedInto(pane).trim())
        assertFalse(rex.holds(pane.sessionId), "nothing keeps the phone attached afterwards")
        // The terminal takes files again afterwards.
        rex.upload(pane.sessionId, pane.id, listOf(Outgoing("again.txt", temp(5))))
        delay(300)
        assertTrue(rex.typedInto(pane).trim().endsWith("again.txt"))
        rex.delete(pane.sessionId)
    }

    @Test fun leavingTheTerminalDoesNotStopAnUpload() = live { rex ->
        val pane = rex.create("leave", Launch("/tmp", "cat"))
        val view = LivePane(rex, pane.sessionId, pane.id); view.fit(60, 20)
        val watching = launch { view.run() }
        withTimeout(10.seconds) { view.columns.first { it == 60 } }
        val started = CompletableDeferred<Unit>()
        val sending = async(Dispatchers.Default) { rex.upload(pane.sessionId, pane.id, listOf(Outgoing("a.bin", temp(30_000_000)), Outgoing("b.bin", temp(1_000)))) { if (it > 0) started.complete(Unit) } }
        started.await(); watching.cancelAndJoin()
        sending.await(); delay(300)
        assertTrue(rex.typedInto(pane).trim().endsWith("b.bin"))
        rex.delete(pane.sessionId)
    }

    @Test fun aFileOverTheServersLimitIsRefusedBeforeItIsSent() = live { rex ->
        val pane = rex.create("large", Launch("/tmp", "cat"))
        val huge = File.createTempFile("upload", ".bin").apply { deleteOnExit(); java.io.RandomAccessFile(this, "rw").use { it.setLength(MAX_UPLOAD_BYTES + 1) } }
        val e = assertFailsWith<RexException> { rex.upload(pane.sessionId, pane.id, listOf(Outgoing("huge.bin", huge))) { fail("sent some of it") } }
        assertEquals("too_large", e.code)
        rex.delete(pane.sessionId)
    }

    /**
     * A file sent while an agent asks for approval mustn't answer for the person. Leave agents at an
     * approval prompt on the test server and name their sessions in REX_TEST_ASKING_SESSIONS.
     */
    @Test fun aPathDoesNotAnswerAnApprovalPrompt() {
        val labels = System.getenv("REX_TEST_ASKING_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(labels.isNotEmpty())
        live { rex ->
            for (label in labels) {
                val pane = rex.sessions.first { it != null }!!.first { it.label == label }.panes.first()
                // The numbered answers on offer, wherever the highlight is.
                suspend fun answers() = Regex("(?m)\\d\\. (Yes|No).*$").findAll(rex.text(pane)).map { it.value.trim() }.toList()
                val before = answers()
                assertTrue(before.isNotEmpty(), "$label isn't at an approval prompt")
                rex.upload(pane.sessionId, pane.id, listOf(Outgoing("1 y 2.txt", temp(5))))
                delay(2_000)
                val after = answers()
                println("ASKING $label before=$before after=$after\n${rex.text(pane).trimEnd()}")
                assertEquals(before, after, label)
                // Nor may a message: Codex takes the y in "maybe" for yes.
                if (rex.lettersAnswer(pane.sessionId, pane.id)) {
                    assertFailsWith<IOException> { LivePane(rex, pane.sessionId, pane.id).submit("maybe later") }
                    delay(1_000)
                    assertEquals(before, answers(), "$label after a message")
                    println("ASKING $label held the message")
                }
            }
        }
    }

    /**
     * Hands each real agent a picture and a text file as the phone does, asks what is in them, and
     * checks that it really looked. It costs one short model call each. On the test server, start
     * each agent in a session at an empty prompt, then set REX_TEST_AGENT_SESSIONS as for [AgentScrollTest].
     */
    @ResourceLock("agents")
    @Test fun agentsSeeWhatTheyAreSent() {
        val labels = System.getenv("REX_TEST_AGENT_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(labels.isNotEmpty())
        live { rex ->
            val sessions = rex.sessions.first { it != null }!!
            val failures = java.util.Collections.synchronizedList(ArrayList<String>())
            coroutineScope { for (label in labels) launch(Dispatchers.Default) {
                val pane = sessions.firstOrNull { it.label == label }?.panes?.first() ?: run { failures += "$label: no such session"; return@launch }
                // Told apart from anything on the screen already, and from the other agents' runs.
                val number = (1000..9999).random().toString(); val word = "zebra${(100..999).random()}"
                val picture = File.createTempFile("upload", ".png").apply { deleteOnExit() }
                val image = java.awt.image.BufferedImage(900, 500, java.awt.image.BufferedImage.TYPE_INT_RGB)
                image.createGraphics().apply {
                    color = java.awt.Color.WHITE; fillRect(0, 0, 900, 500); color = java.awt.Color.BLACK
                    font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 260); drawString(number, 120, 340); dispose()
                }
                javax.imageio.ImageIO.write(image, "png", picture)
                val text = File.createTempFile("upload", ".txt").apply { deleteOnExit(); writeText("The word is $word\n") }
                val view = LivePane(rex, pane.sessionId, pane.id); view.fit(46, 40)
                val watching = launch { view.run() }
                try {
                    rex.upload(pane.sessionId, pane.id, listOf(Outgoing("Screenshot 1.png", picture), Outgoing("notes.txt", text)))
                    delay(1_500)
                    println("SENT $label\n${rex.text(pane).trimEnd()}")
                    view.submit("Look at the image and read the text file. Reply with only the number in the image, then the word in the file.")
                    val ok = withTimeoutOrNull(120.seconds) { while (rex.text(pane).let { number !in it || word !in it }) delay(500); true } ?: false
                    println("ANSWER $label wanted=$number $word ok=$ok\n${rex.text(pane).trimEnd()}")
                    if (!ok) failures += "$label: didn't answer $number $word"
                } finally { watching.cancelAndJoin() }
            } }
            assertTrue(failures.isEmpty(), failures.joinToString("; "))
        }
    }
}
