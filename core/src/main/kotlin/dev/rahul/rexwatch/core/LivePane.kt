package dev.rahul.rexwatch.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.Base64

/**
 * One terminal while it is on screen.
 *
 * Full-screen programs, such as Claude Code, Codex and pi, are drawn from the terminal stream: a
 * small emulator ([Vt]) applies their output as it arrives, so a redraw shows after one trip from
 * the server instead of a request per frame. Whenever the stream goes quiet the emulator is checked
 * against the server's own screen, and takes the server's if they differ; quiet means nothing is
 * in flight, so that copy is exact. Everything else, a shell and its scrollback, is read with
 * `terminal.format`, already laid out and coloured by the server.
 */
class LivePane(private val rex: Rex, val sessionId: String, val paneId: String) {
    private val _screen = MutableStateFlow(Screen.Empty)
    private val _columns = MutableStateFlow<Int?>(null)
    /** The terminal's width in columns, as the server has it. */
    val columns: StateFlow<Int?> = _columns
    val screen: StateFlow<Screen> = _screen

    private val dirty = Channel<Unit>(Channel.CONFLATED)
    private val frames = Channel<Unit>(Channel.CONFLATED)
    private val size = MutableStateFlow<Pair<Int, Int>?>(null)
    private val notches = Channel<Int>(Channel.UNLIMITED)
    @Volatile private var detachOnExit = true

    /**
     * Stay attached to the session after this pane stops. Detaching frees what this phone closed
     * there, so a tab closed from this pane could no longer be brought back.
     */
    fun keepAttached() { detachOnExit = false }

    // The emulator and what feeds it. The stream's thread writes; frames and checks read, under the lock.
    private val lock = Any()
    private var vt = newVt()
    @Volatile private var trusted = false
    // Only once the stream's plain output has begun can the emulator keep up with the screen.
    @Volatile private var live = false
    @Volatile private var quietSince = System.nanoTime()
    private val received = java.util.concurrent.atomic.AtomicLong()
    private var checked = -1L
    private var syncSince = 0L

    /** Times the emulator disagreed with the server and was corrected; tests expect none. */
    internal val corrections = java.util.concurrent.atomic.AtomicInteger()
    internal val checks = java.util.concurrent.atomic.AtomicInteger()
    internal fun emulatorText(): String? = synchronized(lock) { if (trusted) vt.text() else null }
    /** True once the screen on show comes from the emulator. */
    internal val streaming get() = synchronized(lock) { trusted && vt.alternate }

    private fun newVt(columns: Int = 80, rows: Int = 24) = Vt(columns, rows).also { t ->
        t.onRexMessage = { json -> onRex(t, json) }
    }

    private fun onRex(t: Vt, json: String) {
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return
        if (o.str("type") == "resize") {
            val c = o.int("cols") ?: return; val r = o.int("rows") ?: return
            t.resize(c, r)
            // Its owner field names who set this size, which can be a client that has since lost the
            // terminal; who owns it now comes from the claim and from block_owner_changed instead.
            _columns.value = c
        }
    }

    // Who the terminal's size follows. The phone takes it on opening; after another client takes it
    // back, the phone leaves it there, even across reconnects, until asked with [fitHere].
    @Volatile private var wantOwner = true
    private val _owner = MutableStateFlow<String?>(null)
    private val _sizedElsewhere = MutableStateFlow(false)

    /** True while another client, such as the desktop, sets this terminal's size. */
    val sizedElsewhere: StateFlow<Boolean> = _sizedElsewhere

    private fun owned(by: String?) {
        _owner.value = by
        val me = rex.connection.clientId
        _sizedElsewhere.value = by != null && me != null && by != me
        if (_sizedElsewhere.value) wantOwner = false else if (by != null && by == me) wantOwner = true
    }

    /** Takes the terminal's size back for this phone, after another client took it. */
    suspend fun fitHere() {
        wantOwner = true
        claim()
        size.value?.let { s -> rex.terminal(sessionId, paneId, "resize", buildJsonObject { put("columns", s.first); put("rows", s.second) }) }
        dirty.trySend(Unit)
    }

    private suspend fun claim() {
        val r = rex.connection.call("session.own_block", buildJsonObject {
            put("session_id", sessionId); putJsonArray("block_ids") { add(paneId) }; put("mode", "take")
        })
        owned((r["blocks"] as? JsonArray)?.firstOrNull()?.let { it as? kotlinx.serialization.json.JsonObject }?.str("owner"))
    }

    /** The size that fits this phone. Taken while the pane is open, and handed back after. */
    fun fit(columns: Int, rows: Int) { size.value = columns.coerceIn(20, 400) to rows.coerceIn(5, 200) }

    /** Scrolls a program that keeps its own history, [lines] notches; negative goes back. */
    fun wheel(lines: Int) { if (lines != 0) notches.trySend(lines) }

    /** Runs until cancelled, following reconnects. */
    suspend fun run() {
        try {
            while (true) {
                rex.link.first { it is LinkState.Online }
                try { follow() } catch (e: IOException) {
                    if (e is RexException && (e.code == "session_not_found" || e.code == "not_found")) throw e
                }
                delay(500)
            }
        } finally {
            // On leaving, not on opening: the result stays named above the terminal while it is read.
            if (_screen.value !== Screen.Empty) rex.looked(paneId)
            // Give the pane back so the desktop returns to its own size.
            // Forwards and uploads in this session need the phone attached: give back only this terminal then.
            if (detachOnExit) withContext(NonCancellable) {
                val release = if (rex.holds(sessionId)) "session.disown_block" else "session.detach"
                withTimeoutOrNull(3_000) { runCatching { rex.connection.call(release, ids(release == "session.disown_block")) } }
            }
        }
    }

    private suspend fun follow() = coroutineScope {
        rex.connection.call("session.attach", ids(false))
        val owners = launch { rex.owners.collect { if (it.paneId == paneId) owned(it.owner) } }
        if (wantOwner) claim() else readOwner()
        synchronized(lock) { vt = newVt(); trusted = false; live = false; checked = -1 }
        val gone = CompletableDeferred<String>()
        val resize = launch { size.collect { s -> if (s != null) { rex.terminal(sessionId, paneId, "resize", buildJsonObject { put("columns", s.first); put("rows", s.second) }); dirty.trySend(Unit) } } }
        val wheel = launch {
            for (n in notches) {
                // Everything queued since the last write goes in one, so a swipe costs one round trip, not one per line.
                var total = n
                while (true) total += notches.tryReceive().getOrNull() ?: break
                if (total != 0) type(wheelReport(total, screen.value, size.value))
            }
        }
        val socket = openStream(gone)
        // Shells and anything else not full screen: the server's own screen, read when output arrives.
        val reader = launch {
            dirty.trySend(Unit)
            for (x in dirty) {
                if (streaming) continue
                val began = System.nanoTime()
                val read = read()
                if (!streaming) _screen.value = read
                // Leave room between reads: more for screens that are slow to fetch.
                val took = (System.nanoTime() - began) / 1_000_000
                delay((took / 2).coerceIn(16, 1_000))
            }
        }
        // Full-screen programs: a frame from the emulator whenever output arrives, at most one a display frame.
        val painter = launch {
            for (x in frames) {
                val frame = synchronized(lock) {
                    // Mid-way through a synchronized update the screen is half drawn: wait for its end, but not forever.
                    val waiting = vt.synchronizing && System.nanoTime() - syncSince < 200_000_000
                    if (trusted && vt.alternate && !waiting) vt.snapshot() else null
                }
                if (frame != null) _screen.value = frame else if (synchronized(lock) { vt.synchronizing }) { delay(16); frames.trySend(Unit) }
                delay(16)
            }
        }
        val checker = launch { while (true) { delay(120); check() } }
        try {
            val reason = gone.await()
            if (reason == "block closed") throw RexException("not_found", "This terminal has closed")
        } finally {
            owners.cancel(); resize.cancel(); reader.cancel(); wheel.cancel(); painter.cancel(); checker.cancel(); socket.cancel()
        }
    }

    /**
     * Once the stream has been quiet for a moment, compares the emulator with the server's screen
     * and takes the server's if they differ. Quiet means no output is in flight, so the copy is exact.
     */
    private suspend fun check() {
        val count = received.get()
        if (!live || count == checked || System.nanoTime() - quietSince < 250_000_000) return
        val vtText = fetchVt()
        if (received.get() != count) return
        val (columns, rows) = synchronized(lock) { vt.columns to vt.rows }
        val server = newVt(columns, rows).apply { nonce = null; feed(vtText) }
        synchronized(lock) {
            if (received.get() != count) return
            checks.incrementAndGet()
            if (!trusted || vt.text() != server.text() || vt.alternate != server.alternate) {
                if (trusted) corrections.incrementAndGet()
                server.nonce = vt.nonce
                vt = server
            }
            trusted = true
            checked = count
        }
        frames.trySend(Unit); dirty.trySend(Unit)
    }

    /** Who owns the terminal now, without claiming it. */
    private suspend fun readOwner() {
        val r = rex.terminal(sessionId, paneId, "size")
        owned(r.str("owner") ?: r.obj("size")?.str("owner"))
    }

    private fun ids(withBlock: Boolean) = buildJsonObject {
        put("session_id", sessionId)
        if (withBlock) putJsonArray("block_ids") { add(paneId) }
    }

    private suspend fun openStream(gone: CompletableDeferred<String>): WebSocket {
        val ticket = rex.connection.call("data.connect", buildJsonObject {
            put("session_id", sessionId); put("block_id", paneId)
            put("data_ref_id", "terminal"); put("subprotocol", "rex.data.terminal.v1")
        }).str("ticket") ?: throw IOException("no ticket")
        val hello = byteArrayOf(1) + Base64.getUrlDecoder().decode(ticket)
        val stream = StreamStart()
        return rex.connection.http.newWebSocket(RexConnection.request(rex.connection.baseUrl, "data"), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(hello.toByteString()) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                synchronized(lock) {
                    val from = stream.accept(data, vt) ?: return
                    vt.feed(data, from, data.size)
                    live = true
                    if (vt.synchronizing && syncSince == 0L) syncSince = System.nanoTime() else if (!vt.synchronizing) syncSince = 0L
                }
                received.incrementAndGet()
                quietSince = System.nanoTime()
                frames.trySend(Unit); dirty.trySend(Unit)
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); gone.complete(reason) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { gone.complete(t.message ?: "dropped") }
        })
    }

    // How much of a shell's history to read. Each keystroke reads the screen again, so normally only
    // the newest part comes, which is quick over a phone's network; the long history comes only
    // while the person scrolls back through it.
    @Volatile private var history = false
    // The length of the whole output at the last read: when it's longer than a read takes, the
    // start is fetched only for its mode switches, not in full only to be thrown away.
    @Volatile private var lastTotal = 0
    /** Bytes the last screen read brought from the server; for tests. */
    internal val lastReadBytes = java.util.concurrent.atomic.AtomicInteger()

    /** Reads the shell's long history while [on], as when the person scrolls back; otherwise only the newest part. */
    fun wantHistory(on: Boolean) {
        if (history == on) return
        history = on
        if (on) dirty.trySend(Unit)
    }

    /** The raw screen and scrollback as the server draws it, in escape sequences: the newest [limit] bytes of it. */
    private suspend fun fetchVt(limit: Int = if (history) READ_BYTES else LIVE_BYTES): String {
        val headOnly = lastTotal > limit
        val first = rex.terminal(sessionId, paneId, "format", buildJsonObject {
            put("format", "vt"); put("extra_cursor", true); put("extra_modes", true); put("max_bytes", if (headOnly) HEAD_BYTES else limit)
        })
        val id = first.int("id")
        var text = first.str("content").orEmpty()
        var bytes = text.length
        lastTotal = first.int("total") ?: text.encodeToByteArray().size
        if (id != null) {
            // Longer than one read: the newest part is what matters, so take the end of it.
            val start = (lastTotal - limit).coerceAtLeast(0)
            var offset = start
            val tail = StringBuilder()
            while (true) {
                val part = rex.terminal(sessionId, paneId, "blob_read", buildJsonObject { put("id", id); put("offset", offset); put("max_bytes", limit) })
                val data = part.str("data").orEmpty()
                tail.append(data); bytes += data.length
                if ((part["eof"] as? JsonPrimitive)?.content == "true" || data.isEmpty()) break
                offset += data.encodeToByteArray().size
            }
            // From the very start, the tail is all of it. Otherwise the mode switches come first in
            // the output, and the line the cut fell in is dropped.
            text = if (start == 0) tail.toString()
                else MODES.findAll(text.take(HEAD_BYTES)).joinToString("") { it.value } + tail.substring(tail.indexOf("\n") + 1)
        }
        lastReadBytes.set(bytes)
        return text
    }

    private suspend fun read(): Screen {
        // The size this phone set, once it has: asking the server would cost a round trip per frame.
        val rows = size.value?.second ?: rex.terminal(sessionId, paneId, "size").let { it.int("rows") ?: it.obj("size")?.int("rows") } ?: 24
        return ScreenParser.parse(fetchVt(), rows)
    }

    /** Types [text] as it is, such as an escape sequence for a key. */
    suspend fun type(text: String) {
        rex.terminal(sessionId, paneId, "write", buildJsonObject { put("data", text) })
        dirty.trySend(Unit)
    }

    /** Enters a prompt and submits it. Return goes on its own, or agents read it as part of a paste. */
    suspend fun submit(text: String) {
        if (text.isNotEmpty()) {
            // The prompt may have opened since the screen last heard, so ask again right before typing.
            if (rex.lettersAnswer(sessionId, paneId)) throw IOException("Codex is asking for your approval. Answer that first.")
            type(if ('\n' in text && screen.value.bracketedPaste) "\u001b[200~$text\u001b[201~" else text)
            // Codex takes a Return this soon after typing for part of a paste, and leaves the message unsent: 80 ms was too soon, 110 enough.
            delay(300)
        }
        type("\r")
    }

    suspend fun press(key: Key) = type(key.sequence(screen.value.applicationCursorKeys))

    internal companion object {
        /** A read while scrolling back through a shell's history. */
        const val READ_BYTES = 200_000
        /** A read of the newest output: a few screens of coloured text, enough to fill the phone's. */
        const val LIVE_BYTES = 32_000
        /** The start of a long output, read only for the mode switches it opens with. */
        const val HEAD_BYTES = 4_000

        /**
         * Wheel notches as the program asked to hear them, placed mid-screen so it doesn't depend on
         * where another client last left its mouse. Negative [lines] goes back through the history.
         */
        fun wheelReport(lines: Int, screen: Screen, size: Pair<Int, Int>?): String {
            val (columns, rows) = size ?: (80 to 24)
            val x = columns / 2 + 1; val y = rows / 2 + 1
            val button = if (lines < 0) 64 else 65
            val one = if (screen.sgrMouse) "\u001b[<$button;$x;${y}M"
                else "\u001b[M" + (32 + button).toChar() + (32 + x.coerceAtMost(223)).toChar() + (32 + y.coerceAtMost(223)).toChar()
            return one.repeat(kotlin.math.abs(lines).coerceAtMost(500))
        }
        val MODES = Regex("\u001b\\[\\?[0-9;]+[hl]")
    }
}

enum class Key(private val normal: String, private val application: String = normal) {
    Enter("\r"), Escape("\u001b"), Tab("\t"), ShiftTab("\u001b[Z"), Interrupt("\u0003"), Backspace("\u007f"),
    Up("\u001b[A", "\u001bOA"), Down("\u001b[B", "\u001bOB"), Right("\u001b[C", "\u001bOC"), Left("\u001b[D", "\u001bOD"),
    PageUp("\u001b[5~"), PageDown("\u001b[6~");

    fun sequence(applicationMode: Boolean) = if (applicationMode) application else normal
}

/**
 * Finds where a terminal stream becomes plain output. It opens with a WELCOME, then a snapshot in
 * Ghostty's own binary format, which this app doesn't read; Rex's first message, a `resize`, comes
 * straight after the snapshot, so output starts where that message does.
 */
internal class StreamStart {
    private var marker: ByteArray? = null
    private var started = false
    private var carry = ByteArray(0)

    /** Where in [data] the emulator should start reading, or null to skip all of it. */
    fun accept(data: ByteArray, vt: Vt): Int? {
        if (started) return 0
        val m = marker
        if (m == null) {
            // WELCOME: 0x81, a 16-byte token, 3 zero bytes, a 32-bit keep time, then the 64-bit nonce.
            if (data.size < 32 || data[0] != 0x81.toByte()) return null
            var n = 0UL
            for (i in 31 downTo 24) n = (n shl 8) or (data[i].toUByte().toULong())
            vt.nonce = n.toString()
            marker = "\u001b_rex1;$n;".encodeToByteArray()
            return null
        }
        val joined = carry + data
        val at = indexOf(joined, m)
        if (at < 0) { carry = joined.copyOfRange((joined.size - m.size + 1).coerceAtLeast(0), joined.size); return null }
        started = true
        // The marker may have begun in the carried bytes: hand those back through the emulator first.
        val inData = at - carry.size
        if (inData < 0) { vt.feed(joined, at, carry.size); carry = ByteArray(0); return 0 }
        carry = ByteArray(0)
        return inData
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}

