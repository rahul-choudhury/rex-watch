package dev.rahul.rexwatch.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream

/** What a folder's files are compared with. */
enum class Compare(internal val word: String) {
    /** Work not committed yet, new files too. */
    Uncommitted("work"),
    LastCommit("commit"),
    /** Everything since leaving the main branch, committed or not. On the main branch, everything not pushed. */
    Branch("branch"),
}

enum class ChangeKind { Edited, New, Deleted, Renamed }

enum class LineKind { Same, Added, Removed }

/** [number] is the line's place in the new file, or in the old one for a removed line. */
data class DiffLine(val kind: LineKind, val number: Int, val text: String)

/** A run of lines around a change. [skipped] unchanged lines lie between it and the one before; [within] is the function it's in, when git knows. */
data class Hunk(val skipped: Int, val within: String, val lines: List<DiffLine>)

data class FileChange(
    val path: String,
    /** Where it was, when renamed. */
    val oldPath: String?,
    val kind: ChangeKind,
    val added: Int,
    val removed: Int,
    val binary: Boolean,
    val hunks: List<Hunk>,
    /** Some or all of its lines were left out, because there are too many. */
    val cut: Boolean,
) {
    val name: String get() = path.substringAfterLast('/')
    val folder: String get() = path.substringBeforeLast('/', "")
}

/** Why there is nothing to compare. */
enum class NoChanges(internal val word: String) { NotARepository("norepo"), NoMainBranch("nobase"), NoCommits("nocommits"), FolderGone("nofolder"), NoGit("nogit") }

data class Changes(
    val compare: Compare,
    /** The repository's top folder. */
    val root: String,
    /** Null when no branch is checked out. */
    val branch: String?,
    /** The branch compared with, or the last commit's message. */
    val against: String?,
    val files: List<FileChange>,
    val problem: NoChanges? = null,
) {
    val added: Int get() = files.sumOf { it.added }
    val removed: Int get() = files.sumOf { it.removed }
}

/**
 * What changed in [folder], read with git on the server. A null [compare] picks for the person:
 * uncommitted work, or the branch when everything is committed.
 *
 * Git runs in a block that no window shows, so nothing appears on the desktop, and works on a copy
 * of the repository's index, so the repository isn't touched.
 */
suspend fun Rex.changes(sessionId: String, paneId: String, folder: String, compare: Compare?): Changes = holding(sessionId) {
    // The server sends files only to a client attached to the session.
    connection.call("session.attach", buildJsonObject { put("session_id", sessionId) })
    val out = "/tmp/rex-watch-${UUID.randomUUID()}"
    try {
        runHidden(sessionId, CHANGES_SCRIPT, folder, compare?.word ?: "auto", out, MAX_DIFF_BYTES.toString())
        val ticket = try {
            terminal(sessionId, paneId, "download_begin", buildJsonObject { put("ref", "download:${UUID.randomUUID()}"); put("path", "$out/result") }).str("ticket")
        } catch (e: RexException) { throw if (e.code == "not_found" || e.code == "bad_request") IOException("The server couldn't run git") else e }
        val packed = receive(ticket ?: throw IOException("Rex gave no ticket"))
        withContext(Dispatchers.Default) { parseChanges(GZIPInputStream(packed.inputStream()).readBytes().decodeToString()) }
    } finally {
        // It holds the person's code, so it goes even if they have left the screen. One missed is swept up next time.
        withContext(NonCancellable) { withTimeoutOrNull(5_000) { try { runHidden(sessionId, "rm -rf -- \"$1\"\nexit 0", out) } catch (_: IOException) {} } }
    }
}

/** Runs a shell script in a block that no window shows, and waits for it to end. It must exit with 0, or its block stays. */
private suspend fun Rex.runHidden(sessionId: String, script: String, vararg args: String) {
    var id: String? = null
    var ended = false
    try {
        // Leaving just as it starts must still learn its ID, inside here, or nothing could stop it.
        withContext(NonCancellable) {
            id = connection.call("session.new_block", buildJsonObject {
                put("session_id", sessionId); put("flavor", "${Rex.TERMINAL}.shell"); put("label", "phone: changes")
                put("idempotency_key", UUID.randomUUID().toString())
                putJsonObject("options") { putJsonArray("command") { add("sh"); add("-c"); add(script); add("sh"); args.forEach { add(it) } } }
            }).str("block_id") ?: throw IOException("Rex started nothing")
        }
        val dropped = connection.state.filter { it is LinkState.Offline }.map { false }
        ended = withTimeoutOrNull(HIDDEN_TIMEOUT_MS) { merge(closedBlocks.filter { it == id }.map { true }, dropped).first() }
            ?: throw IOException("Git took too long")
        if (!ended) throw IOException("The connection dropped")
    } finally {
        val left = id
        if (!ended && left != null) withContext(NonCancellable) {
            try { connection.call("block.close", buildJsonObject { put("session_id", sessionId); put("block_id", left) }) } catch (_: IOException) {}
        }
    }
}

/** A file's bytes over their own data connection. An empty message ends the server's side. */
private suspend fun Rex.receive(ticket: String): ByteArray = withContext(Dispatchers.IO) {
    val done = CompletableDeferred<ByteArray>()
    val progress = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    val ws = connection.http.newWebSocket(RexConnection.request(connection.baseUrl, "data", Forwards.BYTES), object : WebSocketListener() {
        private var welcomed = false
        private val got = Buffer()
        override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send((byteArrayOf(1) + Base64.getUrlDecoder().decode(ticket)).toByteString()) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            progress.trySend(Unit)
            when {
                !welcomed -> if (bytes.size == 32 && bytes[0] == 0x81.toByte()) welcomed = true else fail("Rex refused the download")
                bytes.size == 0 -> { webSocket.send(ByteString.EMPTY); done.complete(got.readByteArray()) }
                else -> got.write(bytes)
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); fail(reason.ifBlank { "Rex stopped it ($code)" }) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(t.message ?: "The connection dropped")
        private fun fail(why: String) { done.completeExceptionally(IOException(why)); progress.close() }
    })
    try {
        // A slow network is fine for as long as something keeps arriving.
        while (!done.isCompleted) withTimeoutOrNull(20_000) { progress.receiveCatching() } ?: throw IOException("Rex did not answer")
        done.await()
    } finally { ws.cancel() }
}

private const val HIDDEN_TIMEOUT_MS = 40_000L
/** As much of a diff as the phone will read. Every file is still listed, with its counts. */
private const val MAX_DIFF_BYTES = 4_000_000
/** The most lines of one file worth drawing on a phone. */
internal const val MAX_FILE_LINES = 5_000
private const val MAX_LINE_CHARS = 1_000

/**
 * Arguments: the folder, what to compare, where to leave the result, and the most bytes of diff.
 * The result is gzipped: "key value" lines, a NUL, then git's raw list, counts and patch.
 */
private val CHANGES_SCRIPT = $$"""
umask 077
export LC_ALL=C GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0
dir=$1 mode=$2 out=$3 max=$4
find /tmp/ -maxdepth 1 -user "$(id -u)" -name 'rex-watch-*' -mmin +60 -exec rm -rf {} + 2>/dev/null
mkdir "$out" || exit 0
: > "$out/body"
finish() {
  { printf 'status %s\nmode %s\nroot %s\nbranch %s\nagainst %s\n' "$1" "$mode" "$root" "$branch" "$against"
    [ "$1" = failed ] && printf 'message %s\n' "$(tail -n 1 "$out/err")"
    printf '\0'; cat "$out/body"; } | gzip -c > "$out/part"
  mv "$out/part" "$out/result"
  exit 0
}
limit=; command -v timeout >/dev/null && limit='timeout 30'
command -v git >/dev/null || finish nogit
cd "$dir" 2>/dev/null || finish nofolder
if ! root=$(git rev-parse --show-toplevel 2>"$out/err"); then
  grep -q 'not a git repository' "$out/err" && finish norepo
  finish failed
fi
cd "$root" || finish nofolder
branch=$(git symbolic-ref --short -q HEAD)
empty=$(git hash-object -t tree /dev/null)
head=$(git rev-parse -q --verify HEAD) || head=

# New files show only once the index knows of them, so a copy of it is told.
if [ "$mode" != commit ]; then
  cp "$(git rev-parse --git-path index)" "$out/index" 2>/dev/null
  GIT_INDEX_FILE=$out/index; export GIT_INDEX_FILE
  $limit git add -A -N --ignore-errors . >/dev/null 2>&1
fi

# The main branch, as known here and on origin: leaving from the nearer of the two.
main=$(git symbolic-ref --short -q refs/remotes/origin/HEAD); main=${main#origin/}
for n in main master; do
  [ -n "$main" ] && break
  { git rev-parse -q --verify "refs/heads/$n" || git rev-parse -q --verify "refs/remotes/origin/$n"; } >/dev/null && main=$n
done
base=
if [ -n "$main" ] && [ -n "$head" ]; then
  set --
  git rev-parse -q --verify "refs/remotes/origin/$main" >/dev/null && set -- "refs/remotes/origin/$main"
  [ "$branch" != "$main" ] && git rev-parse -q --verify "refs/heads/$main" >/dev/null && set -- "$@" "refs/heads/$main"
  [ $# -gt 0 ] && base=$(git merge-base HEAD "$@")
fi

if [ "$mode" = auto ]; then
  mode=work
  if [ -n "$base" ] && $limit git diff --quiet --no-ext-diff HEAD && ! $limit git diff --quiet --no-ext-diff "$base"; then mode=branch; fi
fi
case $mode in
  work) set -- "${head:-$empty}" ;;
  commit)
    [ -n "$head" ] || finish nocommits
    against=$(git log -1 --format=%s)
    set -- "$(git rev-parse -q --verify HEAD^ || echo "$empty")" HEAD ;;
  branch)
    [ -n "$head" ] || finish nocommits
    [ -n "$base" ] || finish nobase
    against=$main; [ "$branch" = "$main" ] && against=origin/$main
    set -- "$base" ;;
esac
{ $limit git -c core.quotePath=false diff --raw --numstat -p -z -M -U3 --no-color --no-ext-diff --no-textconv \
    --submodule=short --src-prefix=a/ --dst-prefix=b/ "$@" -- 2>"$out/err"; echo $? > "$out/code"; } | head -c "$max" > "$out/body"
# 141 is git stopped by head, having said enough.
case $(cat "$out/code") in 0|141|'') finish ok ;; 124) echo 'Git took too long' > "$out/err" ;; esac
finish failed
""".trim()

/** Reads what [CHANGES_SCRIPT] leaves. */
internal fun parseChanges(text: String): Changes {
    val head = text.substringBefore('\u0000').lines().associate { it.substringBefore(' ') to it.substringAfter(' ', "") }
    val status = head["status"] ?: throw IOException("The server's answer made no sense")
    if (status == "failed") throw IOException(head["message"].orEmpty().removePrefix("fatal: ").ifBlank { "Git failed" })
    return Changes(
        compare = Compare.entries.firstOrNull { it.word == head["mode"] } ?: Compare.Uncommitted,
        root = head["root"].orEmpty(), branch = head["branch"]?.ifBlank { null }, against = head["against"]?.ifBlank { null },
        files = if (status == "ok") parseDiff(text.substringAfter('\u0000')) else emptyList(),
        problem = NoChanges.entries.firstOrNull { it.word == status },
    )
}

/** Reads `git diff --raw --numstat -p -z`: what happened to each file, how many lines, then the lines themselves. */
internal fun parseDiff(out: String): List<FileChange> {
    var at = 0
    fun field(): String? { val end = out.indexOf('\u0000', at); if (end < 0) return null; return out.substring(at, end).also { at = end + 1 } }

    val files = LinkedHashMap<String, FileChange>()
    while (at < out.length && out[at] == ':') {
        val status = field()!!.substringAfterLast(' ')
        val first = field() ?: break
        // Renames and copies name two files.
        val second = if (status[0] == 'R' || status[0] == 'C') field() ?: break else null
        val path = second ?: first
        val kind = when (status[0]) { 'A', 'C' -> ChangeKind.New; 'D' -> ChangeKind.Deleted; 'R' -> ChangeKind.Renamed; else -> ChangeKind.Edited }
        files[path] = FileChange(path, second?.let { first }, kind, 0, 0, binary = false, hunks = emptyList(), cut = false)
    }
    while (at < out.length && out[at] != '\u0000') {
        val (added, removed, name) = field()?.split('\t', limit = 3)?.takeIf { it.size == 3 } ?: break
        val path = name.ifEmpty { field(); field() ?: break }
        files[path]?.let { files[path] = it.copy(added = added.toIntOrNull() ?: 0, removed = removed.toIntOrNull() ?: 0, binary = added == "-") }
    }
    at++

    // Each patch opens with both names. They are matched whole, since a name may itself hold " b/".
    val byHeader = files.values.associate { "diff --git ${gitName("a/" + (it.oldPath ?: it.path))} ${gitName("b/" + it.path)}" to it.path }
    val patches = HashMap<String, Patch>()
    var patch: Patch? = null
    while (at < out.length) {
        var end = out.indexOf('\n', at)
        // The last line may have been cut short.
        val whole = end >= 0
        if (!whole) end = out.length
        if (out.startsWith("diff --git ", at)) patch = byHeader[out.substring(at, end)]?.let { patches.getOrPut(it, ::Patch) }
        else if (whole) patch?.read(out, at, end)
        at = end + 1
    }
    return files.values.map { f ->
        val hunks = patches[f.path]?.hunks().orEmpty()
        val shown = hunks.sumOf { h -> h.lines.count { it.kind != LineKind.Same } }
        f.copy(hunks = hunks, cut = !f.binary && shown < f.added + f.removed)
    }
}

/** One file's patch, as it is read. A file that became a link, or the other way round, comes as two. */
private class Patch {
    private class Open(val skipped: Int, val within: String) { val lines = ArrayList<DiffLine>() }
    private val open = ArrayList<Open>()
    private var old = 0; private var new = 0
    private var oldLeft = 0; private var newLeft = 0
    private var count = 0

    fun hunks() = open.map { Hunk(it.skipped, it.within, it.lines) }.filter { it.lines.isNotEmpty() }

    fun read(s: String, from: Int, to: Int) {
        if (oldLeft <= 0 && newLeft <= 0) {
            val m = if (s.startsWith("@@ ", from)) HUNK.matchAt(s.substring(from, to), 0) else null
            if (m != null) {
                val (o, on, n, nn, within) = m.destructured
                oldLeft = on.toIntOrNull() ?: 1; newLeft = nn.toIntOrNull() ?: 1
                // A side with no lines names the line before it.
                val start = n.toInt() + if (newLeft == 0) 1 else 0
                val after = if (open.isEmpty()) 1 else new
                old = o.toInt() + if (oldLeft == 0) 1 else 0; new = start
                open += Open((start - after).coerceAtLeast(0), within.trim())
            }
            return
        }
        val kind = when (if (from < to) s[from] else ' ') { '+' -> LineKind.Added; '-' -> LineKind.Removed; ' ' -> LineKind.Same; else -> return }
        val number = if (kind == LineKind.Removed) old else new
        if (kind != LineKind.Added) { old++; oldLeft-- }
        if (kind != LineKind.Removed) { new++; newLeft-- }
        if (count++ >= MAX_FILE_LINES) return
        val start = minOf(from + 1, to)
        val text = if (to - start > MAX_LINE_CHARS) s.substring(start, start + MAX_LINE_CHARS) + "…" else s.substring(start, to)
        open.last().lines += DiffLine(kind, number, text.trimEnd('\r').replace("\t", "    "))
    }

    private companion object { val HUNK = Regex("""@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)""") }
}

/** A name as git writes it in a patch: in quotes, as in C, when it holds something awkward. */
private fun gitName(name: String): String {
    if (name.none { it < ' ' || it == '"' || it == '\\' || it == '\u007f' }) return name
    return buildString {
        append('"')
        for (ch in name) when (ch) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\t' -> append("\\t"); '\n' -> append("\\n"); '\r' -> append("\\r")
            '\u0007' -> append("\\a"); '\b' -> append("\\b"); '\u000b' -> append("\\v"); '\u000c' -> append("\\f")
            else -> if (ch < ' ' || ch == '\u007f') append("\\%03o".format(ch.code)) else append(ch)
        }
        append('"')
    }
}
