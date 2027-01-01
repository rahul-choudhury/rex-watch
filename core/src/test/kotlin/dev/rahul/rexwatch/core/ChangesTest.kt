package dev.rahul.rexwatch.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

/** Reading what changed in a repository. The live half needs a throwaway server on this machine: see the README. */
@Execution(ExecutionMode.SAME_THREAD) // they count what is left in /tmp
class ChangesTest {
    private val nul = "\u0000"

    @Test fun readsHunksAndNumbers() {
        val f = parseDiff(
            ":100644 100644 1 2 M${nul}a b/x.kt${nul}2\t1\ta b/x.kt$nul$nul" +
                "diff --git a/a b/x.kt b/a b/x.kt\nindex 1..2 100644\n--- a/a b/x.kt\n+++ b/a b/x.kt\n" +
                "@@ -10,3 +10,3 @@ fun one() {\n same\n--- gone\n+++ here\n same\n@@ -40 +40,2 @@\n \tlast\n+diff --git a/q b/q\n\\ No newline at end of file\n",
        ).single()
        assertEquals("x.kt" to "a b", f.name to f.folder)
        assertEquals(listOf(9 to "fun one() {", 27 to ""), f.hunks.map { it.skipped to it.within })
        assertEquals(listOf(10, 11, 11, 12), f.hunks[0].lines.map { it.number })
        assertEquals(DiffLine(LineKind.Removed, 11, "-- gone"), f.hunks[0].lines[1])
        assertEquals(listOf("    last", "diff --git a/q b/q"), f.hunks[1].lines.map { it.text })
        assertFalse(f.cut)
    }

    @Test fun aPatchCutShortSaysSo() {
        val head = ":100644 100644 1 2 M${nul}a${nul}:100644 100644 1 2 M${nul}b${nul}2\t0\ta${nul}1\t0\tb$nul$nul"
        val files = parseDiff(head + "diff --git a/a b/a\n--- a/a\n+++ b/a\n@@ -1 +1,3 @@\n x\n+one\n+tw")
        assertEquals(listOf(true, true), files.map { it.cut })
        assertEquals(listOf("x", "one"), files[0].hunks.single().lines.map { it.text })
        assertEquals(1, files[1].added)
    }

    @Test fun failuresSpeakForThemselves() {
        assertEquals(NoChanges.NotARepository, parseChanges("status norepo\nmode auto\nroot \nbranch \nagainst \n$nul").problem)
        assertEquals("detected dubious ownership", assertFails { parseChanges("status failed\nmessage fatal: detected dubious ownership\n$nul") }.message)
    }

    private val url = System.getenv("REX_TEST_URL").orEmpty()

    private fun File.git(vararg args: String): String {
        val p = ProcessBuilder("git", "-c", "user.name=t", "-c", "user.email=t@example.com", *args).directory(this).redirectErrorStream(true).start()
        val said = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), said)
        return said
    }

    private fun live(block: suspend (Rex, Pane, File) -> Unit) {
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        val dir = Files.createTempDirectory("rex changes").toFile()
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start(); withTimeout(30.seconds) { rex.sessions.first { it != null } }
                val pane = rex.create("changes", Launch(dir.path))
                try {
                    val view = rex.view(pane)
                    block(rex, pane, dir)
                    assertEquals(view, rex.view(pane), "nothing showed on the desktop")
                    assertEquals(listOf(pane.id), rex.blocks(pane), "no hidden block is left behind")
                } finally { rex.delete(pane.sessionId) }
            } finally { rex.connection.stop(); scope.cancel(); dir.deleteRecursively() }
        }
    }
    private suspend fun Rex.view(p: Pane) = connection.call("session.view", buildJsonObject { put("session_id", p.sessionId) })
    private suspend fun Rex.blocks(p: Pane) = connection.call("session.list_blocks", buildJsonObject { put("session_id", p.sessionId) }).list("blocks").map { it.str("block_id") }
    private suspend fun Rex.read(p: Pane, dir: File, c: Compare? = null) = changes(p.sessionId, p.id, dir.path, c)
    private fun leftovers() = File("/tmp").list { _, n -> n.startsWith("rex-watch-") }.orEmpty().toSet()

    @Test fun everyKindOfChange() = live { rex, pane, dir ->
        val before = leftovers()
        dir.git("init", "-q", "-b", "main")
        assertEquals(NoChanges.NoCommits, rex.read(pane, dir, Compare.LastCommit).problem)
        File(dir, "a.txt").writeText("a\n"); File(dir, "gone.txt").writeText("d\n"); File(dir, "bin").writeBytes(byteArrayOf(1, 0, 2))
        File(dir, "was.txt").writeText((1..20).joinToString("\n", postfix = "\n")); File(dir, "turns").writeText("file\n"); File(dir, ".gitignore").writeText("build\n")
        assertEquals(6, rex.read(pane, dir).files.size, "new files show before the first commit")
        dir.git("add", "."); dir.git("commit", "-qm", "First one")
        assertEquals(emptyList(), rex.read(pane, dir).files)
        assertEquals("First one" to 6, rex.read(pane, dir, Compare.LastCommit).let { it.against to it.files.size })

        File(dir, "a.txt").appendText("b\n"); File(dir, "gone.txt").delete(); File(dir, "bin").writeBytes(byteArrayOf(1, 0, 3))
        dir.git("mv", "was.txt", "is.txt"); File(dir, "is.txt").appendText("21\n")
        File(dir, "turns").delete(); Files.createSymbolicLink(File(dir, "turns").toPath(), File("a.txt").toPath())
        val odd = "we\"ird é\t日本.txt"; File(dir, odd).writeText("q"); File(dir, "sub").mkdir(); File(dir, "sub/new file.kt").writeText("one\ntwo\n")
        File(dir, "build").writeText("ignored")
        val index = File(dir, ".git/index").readBytes(); val status = dir.git("status", "--porcelain")
        // From a folder inside, as agents often are.
        val now = rex.read(pane, File(dir, "sub"))
        assertContentEquals(index, File(dir, ".git/index").readBytes(), "the repository's own index is left alone")
        assertEquals(status, dir.git("status", "--porcelain"))
        assertEquals(Compare.Uncommitted to "main", now.compare to now.branch)
        val files = now.files.associateBy { it.path }
        assertEquals(setOf("a.txt", "gone.txt", "bin", "is.txt", "turns", odd, "sub/new file.kt"), files.keys)
        assertTrue(files.values.none { it.cut }, files.values.filter { it.cut }.toString())
        assertEquals(ChangeKind.Deleted, files["gone.txt"]!!.kind)
        assertEquals(ChangeKind.Renamed to "was.txt", files["is.txt"]!!.let { it.kind to it.oldPath })
        assertTrue(files["bin"]!!.binary)
        assertEquals(listOf("q"), files[odd]!!.hunks.single().lines.map { it.text })
        assertEquals(listOf(LineKind.Removed, LineKind.Added), files["turns"]!!.hunks.flatMap { h -> h.lines.map { it.kind } })
        assertEquals(2, files["sub/new file.kt"]!!.added)
        assertEquals(before, leftovers(), "the diff isn't left on the server")
    }

    @Test fun theBranchAndThePush() = live { rex, pane, dir ->
        assertEquals(NoChanges.NotARepository, rex.read(pane, dir).problem)
        assertEquals(NoChanges.FolderGone, rex.read(pane, File(dir, "nowhere")).problem)
        val repo = File(dir, "repo").apply { mkdir() }; val origin = File(dir, "origin").apply { mkdir() }
        origin.git("init", "-q", "--bare", "-b", "main"); repo.git("init", "-q", "-b", "main")
        File(repo, "a").writeText("1\n"); repo.git("add", "."); repo.git("commit", "-qm", "one")
        assertEquals(NoChanges.NoMainBranch, rex.read(pane, repo, Compare.Branch).problem)
        repo.git("remote", "add", "origin", origin.path); repo.git("push", "-q", "origin", "main")
        File(repo, "b").writeText("2\n"); repo.git("add", "."); repo.git("commit", "-qm", "two")
        // All committed, so what isn't pushed is what there is to see.
        rex.read(pane, repo).let { assertEquals(Triple(Compare.Branch, "origin/main", listOf("b")), Triple(it.compare, it.against, it.files.map(FileChange::path))) }
        repo.git("checkout", "-qb", "feature")
        File(repo, "c").writeText("3\n"); repo.git("add", "."); repo.git("commit", "-qm", "three"); File(repo, "d").writeText("4\n")
        assertEquals(listOf("d"), rex.read(pane, repo).files.map { it.path })
        rex.read(pane, repo, Compare.Branch).let { assertEquals("main" to listOf("c", "d"), it.against to it.files.map(FileChange::path)) }
        assertEquals(listOf("c"), rex.read(pane, repo, Compare.LastCommit).files.map { it.path })
    }

    @Test fun aHugeDiffIsCutNotRefused() = live { rex, pane, dir ->
        dir.git("init", "-q"); File(dir, "big").writeText((1..900_000).joinToString("\n")); File(dir, "z").writeText("z\n")
        val (big, z) = rex.read(pane, dir).files
        assertEquals(900_000, big.added); assertTrue(big.cut); assertEquals(MAX_FILE_LINES, big.hunks.single().lines.size)
        assertEquals(1, z.added); assertTrue(z.cut)
    }

    /** The person leaves before git is done. */
    @Test fun leavingEarlyTidiesUp() = live { rex, pane, dir ->
        val before = leftovers()
        dir.git("init", "-q"); File(dir, "big").writeText((1..900_000).joinToString("\n"))
        for (wait in listOf(1L, 3, 6, 12, 60, 250, 500)) {
            coroutineScope { val job = launch(Dispatchers.Default) { rex.read(pane, dir) }; delay(wait); job.cancelAndJoin() }
        }
        delay(1_000)
        assertEquals(before, leftovers())
    }

    /** Real agents, each in a repository: their folder is known, and reading changes doesn't disturb them. REX_TEST_AGENT_SESSIONS=claudetest,codextest,pitest */
    @ResourceLock("agents")
    @Test fun everyAgentsFolder() {
        val labels = System.getenv("REX_TEST_AGENT_SESSIONS").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(url.startsWith("http://127.0.0.1:") && labels.isNotEmpty())
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val rex = Rex(RexConnection(url, scope), scope)
            try {
                rex.start(); withTimeout(30.seconds) { rex.sessions.first { it != null } }
                for (label in labels) {
                    val pane = rex.sessions.value!!.first { it.label == label }.panes.first()
                    suspend fun size() = rex.terminal(pane.sessionId, pane.id, "size").let { it.int("columns") to it.int("rows") }
                    val size = size(); val view = rex.view(pane); val blocks = rex.blocks(pane)
                    val read = rex.changes(pane.sessionId, pane.id, assertNotNull(pane.cwd, "$label's folder"), null)
                    if (read.problem == null) assertEquals(File(pane.cwd!!).canonicalPath, File(read.root).canonicalPath, label) else assertEquals(NoChanges.NotARepository, read.problem)
                    println("$label: ${pane.cwd} ${read.problem ?: read.files.map { it.path }}")
                    assertEquals(Triple(size, view, blocks), Triple(size(), rex.view(pane), rex.blocks(pane)), label)
                }
            } finally { rex.connection.stop(); scope.cancel() }
        }
    }
}
