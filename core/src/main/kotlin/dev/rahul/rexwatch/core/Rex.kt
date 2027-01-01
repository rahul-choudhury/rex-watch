package dev.rahul.rexwatch.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject
import java.io.IOException
import java.util.UUID

/** An agent moved into a state a person may want to hear about. */
data class Alert(val sessionId: String, val sessionLabel: String, val paneId: String, val status: ProgramStatus)

/** What to run in a new terminal. An empty command is a plain shell. */
data class Launch(val directory: String?, val command: String = "")

/** A pane's new owner, the client whose screen size it follows; null when no client owns it. */
data class OwnerChange(val paneId: String, val owner: String?)

/** Every session on one server, kept current from its events, and what can be done to them. */
class Rex(val connection: RexConnection, private val scope: CoroutineScope, private val seen: Seen = Seen()) {
    private val _sessions = MutableStateFlow<List<Session>?>(null)
    /** Null until the first answer from the server. */
    val sessions: StateFlow<List<Session>?> = _sessions
    val link: StateFlow<LinkState> = connection.state

    private val _alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val alerts: SharedFlow<Alert> = _alerts

    private val _owners = MutableSharedFlow<OwnerChange>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Panes changing hands between clients, such as the desktop taking one back. */
    val owners: SharedFlow<OwnerChange> = _owners

    private var collecting = false

    /** Forwarded ports: this phone's, and everyone's to list and close. */
    val forwards = Forwards(this, scope)

    /** How many things under way in each session need the phone attached to it. */
    private val held = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Keeps the phone attached to [sessionId] during [block], even when its terminal is left. */
    internal suspend fun <T> holding(sessionId: String, block: suspend () -> T): T {
        held.merge(sessionId, 1, Int::plus)
        try { return block() } finally { held.computeIfPresent(sessionId) { _, n -> if (n > 1) n - 1 else null } }
    }

    /** Whether the phone must stay attached to [sessionId]: its forwards, uploads and reading of changes need it to. */
    internal fun holds(sessionId: String) = forwards.holds(sessionId) || held.containsKey(sessionId)

    private val _closedBlocks = MutableSharedFlow<String>(replay = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Blocks that have closed, the latest kept for anyone who asks just after. */
    internal val closedBlocks: SharedFlow<String> = _closedBlocks

    /** Connects, or connects again after [stop]. What was loaded stays on screen meanwhile. */
    fun start() {
        if (!collecting) { collecting = true; scope.launch { connection.events.collect(::onEvent) } }
        connection.start(::load)
    }

    fun stop() = connection.stop()

    suspend fun load() {
        val listed = connection.call("session.attach_all", buildJsonObject { put("event_scope", "all") }).list("sessions")
        forwards.reclaim()
        val loaded = coroutineScope { listed.map { s -> async { readSession(s.str("session_id")!!) } }.awaitAll() }.filterNotNull()
        val before = _sessions.value
        _sessions.value = loaded.map(seen::applyTo)
        seen.prune(loaded)
        // What changed while the connection was down is news too.
        if (before != null) {
            val known = before.flatMap { it.panes }.associateBy { it.id }
            for (s in loaded) for (p in s.panes) p.statuses.values.forEach { announce(s, p.id, known[p.id]?.statuses?.get(it.id), it, away = true) }
        }
    }

    private suspend fun readSession(id: String): Session? = try {
        val view = connection.call("session.view", buildJsonObject { put("session_id", id) })
        val known = _sessions.value?.firstOrNull { it.id == id }?.panes?.associateBy { it.id }.orEmpty()
        coroutineScope {
            Session(id, view.str("label").orEmpty(), view.list("windows").map { w ->
                val panes = w.list("layers").flatMap { it.list("blocks") }
                    .filter { it.str("creator_name") == TERMINAL }
                    .map { b -> async { readPane(id, b, known[b.str("block_id")]) } }
                Tab(w.str("window_id")!!, w.str("label").orEmpty(), panes.awaitAll())
            })
        }
    } catch (e: RexException) {
        if (e.code == "session_not_found") null else throw e
    }

    private suspend fun readPane(sessionId: String, block: JsonObject, known: Pane?): Pane = coroutineScope {
        val id = block.str("block_id")!!
        // A pane can close while it is being read; what is missing then does not matter.
        suspend fun ask(method: String) = try { terminal(sessionId, id, method) } catch (_: RexException) { null }
        val process = async { ask("process") }
        val status = async { ask("program_status") }
        val title = async { ask("title") }
        val fg = process.await()?.obj("foreground")
        Pane(
            id, sessionId, block.str("label").orEmpty(),
            program = processName(fg) ?: known?.program,
            cwd = fg?.str("cwd") ?: known?.cwd,
            title = title.await()?.str("title")?.ifBlank { null },
            statuses = status.await()?.list("records").orEmpty().map { parseStatus(it) }.associateBy { it.id },
        )
    }

    private fun processName(p: JsonObject?): String? =
        (p?.str("script") ?: p?.str("argv0") ?: p?.str("name"))?.substringAfterLast('/')?.ifBlank { null }

    private suspend fun onEvent(e: RexEvent) {
        when (e.type) {
            "session_created" -> refresh(e.payload.obj("session")?.str("session_id") ?: return)
            "session_destroyed" -> { _sessions.update { all -> all?.filterNot { it.id == e.sessionId } }; e.sessionId?.let(forwards::stopSession) }
            // Another client may close one of this phone's forwards.
            "block_closed" -> e.payload.str("block_id")?.let { forwards.stopHere(it); _closedBlocks.tryEmit(it) }
            "session_moved" -> try { reorder() } catch (_: IOException) {}
            "session_view_changed", "session_label_changed" -> refresh(e.sessionId ?: return)
            "block_event" -> onPaneEvent(e)
            "block_owner_changed" -> e.payload.str("block_id")?.let { _owners.tryEmit(OwnerChange(it, e.payload.str("owner"))) }
        }
    }

    private suspend fun refresh(id: String) {
        val read = try { readSession(id) } catch (_: IOException) { return } ?: return
        _sessions.update { all ->
            val list = all.orEmpty()
            val fresh = seen.applyTo(read)
            if (list.any { it.id == id }) list.map { if (it.id == id) fresh else it } else list + fresh
        }
    }

    private suspend fun reorder() {
        val order = connection.call("session.list").list("sessions").mapNotNull { it.str("session_id") }
        _sessions.update { all -> all?.sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } } }
    }

    private fun onPaneEvent(e: RexEvent) {
        val paneId = e.payload.str("block_id") ?: return
        val body = e.payload.obj("payload") ?: JsonObject(emptyMap())
        when (e.payload.str("name")?.substringAfterLast('.')) {
            "program_status_changed" -> {
                val new = parseStatus(body.obj("record") ?: return, body.str("id").orEmpty())
                val session = _sessions.value?.firstOrNull { it.id == e.sessionId } ?: return
                val old = session.panes.firstOrNull { it.id == paneId }?.statuses?.get(new.id)
                val status = seen.arrived(paneId, old, new)
                updatePane(paneId) { it.copy(statuses = it.statuses + (status.id to status)) }
                announce(session, paneId, old, status)
            }
            "program_status_removed" -> {
                val ids = (body["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                updatePane(paneId) { it.copy(statuses = it.statuses - ids.toSet()) }
            }
            "process_changed" -> body.obj("foreground")?.let { fg ->
                updatePane(paneId) { it.copy(program = processName(fg) ?: it.program, cwd = fg.str("cwd") ?: it.cwd) }
            }
            "title_changed" -> updatePane(paneId) { it.copy(title = body.str("title")?.ifBlank { null }) }
        }
    }

    private fun announce(session: Session, paneId: String, old: ProgramStatus?, new: ProgramStatus, away: Boolean = false) {
        // Only top-level records: a subtask finishing is not the job finishing.
        if ('/' in new.id || new.reported > Activity.Finished) return
        // The same state again is no news while watching, when what came between was seen. After a drop it
        // may be another question, or another task done, and only its time tells.
        if (old?.reported == new.reported && old.waitingFor == new.waitingFor && (!away || old.moment == new.moment)) return
        _alerts.tryEmit(Alert(session.id, session.label, paneId, new))
    }

    /** The person has looked at this pane: what had finished or failed in it is no longer news. */
    internal fun looked(paneId: String) = updatePane(paneId, seen::look)

    private fun updatePane(id: String, change: (Pane) -> Pane) = _sessions.update { all ->
        all?.map { s ->
            if (s.panes.none { it.id == id }) s
            else s.copy(tabs = s.tabs.map { t -> t.copy(panes = t.panes.map { if (it.id == id) change(it) else it }) })
        }
    }

    /** Asks the server whether letters typed into this pane would answer an approval prompt now. */
    suspend fun lettersAnswer(sessionId: String, paneId: String): Boolean =
        terminal(sessionId, paneId, "program_status").list("records").any { parseStatus(it).lettersAnswer }

    // What a person can do.

    /** Creates a session and returns its first pane. */
    suspend fun create(label: String, launch: Launch): Pane {
        val reply = connection.call("session.create", buildJsonObject {
            put("label", label.trim()); put("idempotency_key", UUID.randomUUID().toString())
            putJsonArray("initial_windows") { addJsonObject { put("layout", layout(launch)) } }
        })
        val id = reply.str("session_id")!!
        refresh(id)
        return paneNamed(id, reply.list("initial_windows").first())
    }

    suspend fun addTab(sessionId: String, launch: Launch): Pane {
        val reply = connection.call("session.new_window", buildJsonObject {
            put("session_id", sessionId); put("idempotency_key", UUID.randomUUID().toString()); put("layout", layout(launch))
        })
        refresh(sessionId)
        return paneNamed(sessionId, reply)
    }

    private fun paneNamed(sessionId: String, window: JsonObject): Pane {
        val block = (window["block_ids"] as JsonArray).first().let { (it as JsonPrimitive).content }
        return _sessions.value?.flatMap { it.panes }?.firstOrNull { it.id == block } ?: Pane(block, sessionId, "")
    }

    suspend fun rename(sessionId: String, label: String) {
        connection.call("session.set_label", buildJsonObject { put("session_id", sessionId); put("label", label.trim()) })
    }

    /**
     * Closes the session and every program in it. The server keeps it, hidden and still running,
     * for about a minute, and [undoClose] brings it back in that time.
     */
    suspend fun delete(sessionId: String) {
        val id = buildJsonObject { put("session_id", sessionId) }
        connection.call("session.attach", id)
        connection.call("session.destroy", buildJsonObject { put("session_id", sessionId); put("undoable", true) })
        _sessions.update { all -> all?.filterNot { it.id == sessionId } }
    }

    /** Brings back what this phone closed last. Fails with `not_found` once it is really gone. */
    suspend fun undoClose() { connection.call("client.undo_close"); load() }

    /**
     * Closes a tab and every program in it. The server keeps it, still running, for about a
     * minute, and [undoClose] brings it back in that time, but only while this phone stays
     * attached to the session: see [LivePane.keepAttached].
     */
    suspend fun closeTab(sessionId: String, tabId: String) {
        connection.call("session.attach", buildJsonObject { put("session_id", sessionId) })
        connection.call("session.close_window", buildJsonObject { put("session_id", sessionId); put("window_id", tabId); put("undoable", true) })
        refresh(sessionId)
    }

    /** The folders inside each of [roots], as absolute paths. Any open terminal can answer. */
    suspend fun projects(roots: List<String>): List<String> {
        val pane = _sessions.value?.flatMap { it.panes }?.firstOrNull() ?: return emptyList()
        return coroutineScope {
            roots.map { root ->
                async {
                    val r = try { terminal(pane.sessionId, pane.id, "list_dir", buildJsonObject { put("path", root) }) } catch (_: RexException) { return@async emptyList() }
                    val base = r.str("path").orEmpty().trimEnd('/')
                    r.list("entries").mapNotNull { it.str("name") }.filterNot { it.startsWith(".") }.sorted().map { "$base/$it" }
                }
            }.awaitAll().flatten().distinct()
        }
    }

    internal suspend fun terminal(sessionId: String, paneId: String, method: String, args: JsonObject = JsonObject(emptyMap())) =
        connection.call("$TERMINAL.$method", buildJsonObject { put("session_id", sessionId); put("block_id", paneId); put("args", args) })

    companion object {
        const val TERMINAL = "com.superlogical.terminal"

        /** The agent runs first and leaves a shell behind, so quitting it does not close the pane. */
        internal fun layout(launch: Launch) = buildJsonObject {
            putJsonObject("block") {
                put("flavor", "$TERMINAL.shell")
                putJsonObject("options") {
                    launch.directory?.takeIf { it.isNotBlank() }?.let { put("cwd", it) }
                    if (launch.command.isNotBlank()) {
                        put("interactive", true)
                        putJsonArray("command") { add("sh"); add("-c"); add("${launch.command}\nexec \"\${SHELL:-/bin/sh}\" -l") }
                    }
                }
            }
        }
    }
}
