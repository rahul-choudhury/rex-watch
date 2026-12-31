package dev.rahul.rexwatch.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64

/**
 * A forwarded port: a tunnel block in a session, made by this phone or another client.
 * A dial tunnel is like `ssh -L`: its owner listens at [listen] and the server connects to [target].
 * A listen tunnel is like `ssh -R`: the server listens at [target] and the owner connects onward.
 */
data class Forward(
    val id: String,
    val sessionId: String,
    val sessionLabel: String,
    val dial: Boolean,
    /** The server's side: where a dial tunnel connects, or where a listen tunnel listens. */
    val target: String,
    /** The owner's side, as the owner said, such as 127.0.0.1:3000. */
    val listen: String?,
    /** The client using it now, by name; null when no one is. */
    val ownerName: String?,
    val mine: Boolean,
    val connections: Int,
)

/** A port a program in a terminal listens on, such as a development server's. */
data class OpenPort(val sessionId: String, val sessionLabel: String, val paneId: String, val port: Int, val address: String, val program: String?)

/** One of this phone's forwards, while it listens here. */
data class LocalForward(val id: String, val sessionId: String, val host: String, val port: Int, val localPort: Int) {
    val url: String get() = "http://localhost:$localPort"
}

/**
 * Forwards ports from this phone to the server, and lists and closes everyone's.
 *
 * Each forward is a dial tunnel block that this phone owns. The phone listens on 127.0.0.1, and
 * relays each connection it accepts over its own data connection, `rex.data.bytes.v1` with a
 * `conn:` data source, in both directions. An empty message ends one direction.
 */
class Forwards internal constructor(private val rex: Rex, private val scope: CoroutineScope) {
    private val _local = MutableStateFlow<List<LocalForward>>(emptyList())
    /** This phone's forwards that are listening now. */
    val local: StateFlow<List<LocalForward>> = _local
    private val listeners = java.util.concurrent.ConcurrentHashMap<String, ServerSocket>()

    /** Whether the phone must stay attached to [sessionId], because its forwards live there. */
    fun holds(sessionId: String) = _local.value.any { it.sessionId == sessionId }

    /** Every forward on the server, in every session. */
    suspend fun all(): List<Forward> {
        val c = rex.connection
        val names = try {
            c.call("client.list").list("clients").associate { cl ->
                cl.str("client_id").orEmpty() to (cl.obj("info")?.let { it.str("label") ?: it.str("name") } ?: cl.obj("principal")?.str("node") ?: "another device")
            }
        } catch (_: RexException) { emptyMap() }
        val me = c.clientId
        val sessions = rex.sessions.value.orEmpty()
        return coroutineScope {
            sessions.map { s ->
                async {
                    val blocks = try { c.call("session.list_blocks", buildJsonObject { put("session_id", s.id) }).list("blocks") } catch (_: RexException) { emptyList() }
                    blocks.filter { it.str("creator_name") == TUNNEL }.map { b ->
                        async {
                            val id = b.str("block_id")!!
                            val info = try { rex.call(s.id, id, "$TUNNEL.info") } catch (_: RexException) { return@async null }
                            if (info.str("ssh_agent") == "true") return@async null
                            val owner = b.str("owner")
                            Forward(
                                id, s.id, s.label, dial = info.str("flavor") == "dial",
                                target = info.str("target") ?: info.str("address") ?: info.str("requested_path").orEmpty(),
                                listen = info.str("client_address") ?: info.str("client_target"),
                                ownerName = owner?.let { if (it == me) "this phone" else names[it] ?: "another device" },
                                mine = owner != null && owner == me, connections = info.int("connections") ?: 0,
                            )
                        }
                    }.awaitAll().filterNotNull()
                }
            }.awaitAll().flatten()
        }
    }

    /** The ports programs in every terminal listen on, one entry for each session and port. */
    suspend fun openPorts(): List<OpenPort> = coroutineScope {
        rex.sessions.value.orEmpty().flatMap { s -> s.panes.map { s to it } }.map { (s, p) ->
            async {
                val r = try { rex.terminal(s.id, p.id, "ports") } catch (_: RexException) { return@async emptyList() }
                val processes = r.list("processes").associateBy { it.int("pid") }
                r.list("ports").filter { it.str("protocol") == "tcp" }.mapNotNull { o ->
                    val proc = processes[o.int("pid")]
                    val program = (proc?.str("script") ?: proc?.str("argv0") ?: proc?.str("name"))?.substringAfterLast('/')?.removePrefix("-")
                    OpenPort(s.id, s.label, p.id, o.int("port") ?: return@mapNotNull null, o.str("address").orEmpty(), program)
                }
            }
        }.awaitAll().flatten().distinctBy { it.sessionId to it.port }
    }

    /**
     * Forwards [port] on the server's [host] to this phone, keeping the tunnel in [sessionId].
     * The phone listens on the same port number when it is free, so links that name it still work.
     */
    suspend fun open(sessionId: String, host: String, port: Int): LocalForward {
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            val loopback = InetAddress.getByName("127.0.0.1")
            try { server.bind(InetSocketAddress(loopback, port.takeIf { it >= 1024 } ?: 0)) } catch (_: IOException) { server.bind(InetSocketAddress(loopback, 0)) }
            val c = rex.connection
            c.call("session.attach", buildJsonObject { put("session_id", sessionId) })
            val listen = "127.0.0.1:${server.localPort}"
            val id = c.call("session.new_block", buildJsonObject {
                put("session_id", sessionId); put("flavor", "$TUNNEL.dial")
                put("options", buildJsonObject { put("host", host); put("port", port); put("client_address", listen) })
                put("label", "phone $listen to ${hostPort(host, port)}")
            }).str("block_id") ?: throw IOException("Rex made no tunnel")
            val forward = LocalForward(id, sessionId, host, port, server.localPort)
            listeners[id] = server
            _local.update { it + forward }
            scope.launch(Dispatchers.IO) { accept(server, forward) }
            return forward
        } catch (e: Exception) { server.close(); throw e }
    }

    /** Closes a forward, this phone's or another client's. Nothing can bring it back. */
    suspend fun close(sessionId: String, id: String) {
        try { rex.connection.call("block.close", buildJsonObject { put("session_id", sessionId); put("block_id", id) }) }
        catch (e: RexException) { if (e.code != "not_found" && e.code != "session_not_found") throw e }
        stopHere(id)
    }

    /** Stops listening here, leaving the server's side alone: for a forward whose block is gone. */
    fun stopHere(id: String) {
        listeners.remove(id)?.close()
        _local.update { all -> all.filterNot { it.id == id } }
    }

    internal fun stopSession(sessionId: String) = _local.value.filter { it.sessionId == sessionId }.forEach { stopHere(it.id) }

    /** Stops listening here for every forward, such as when leaving this server for another. */
    fun stopAllHere() = _local.value.forEach { stopHere(it.id) }

    /** After a reconnect: attach again and take each forward back, letting go of any that are gone. */
    internal suspend fun reclaim() {
        for ((sessionId, mine) in _local.value.groupBy { it.sessionId }) {
            try {
                rex.connection.call("session.attach", buildJsonObject { put("session_id", sessionId) })
                rex.connection.call("session.own_block", buildJsonObject {
                    put("session_id", sessionId); putJsonArray("block_ids") { mine.forEach { add(it.id) } }; put("mode", "take")
                })
            } catch (e: RexException) {
                // A missing block fails the whole claim; claim the survivors one by one.
                if (e.code == "session_not_found") stopSession(sessionId)
                else for (f in mine) try {
                    rex.connection.call("session.own_block", buildJsonObject {
                        put("session_id", sessionId); putJsonArray("block_ids") { add(f.id) }; put("mode", "take")
                    })
                } catch (_: RexException) { stopHere(f.id) }
            }
        }
    }

    private fun accept(server: ServerSocket, f: LocalForward) {
        while (!server.isClosed) {
            val socket = try { server.accept() } catch (_: IOException) { break }
            scope.launch(Dispatchers.IO) { try { relay(socket, f) } finally { runCatching { socket.close() } } }
        }
    }

    private suspend fun relay(socket: Socket, f: LocalForward) {
        socket.tcpNoDelay = true
        val ticket = try {
            rex.connection.call("data.connect", buildJsonObject {
                put("session_id", f.sessionId); put("block_id", f.id)
                put("data_ref_id", "conn:${connectionName()}"); put("subprotocol", BYTES)
            }).str("ticket")
        } catch (_: IOException) { null } ?: return
        val welcomed = CompletableDeferred<Boolean>()
        val ended = CompletableDeferred<Unit>()
        val output = socket.getOutputStream()
        // Each side says when it has sent everything; once both have, the stream is done.
        val lock = Any()
        var theirsDone = false
        var oursDone = false
        fun finishIfBoth(w: WebSocket) { if (theirsDone && oursDone) { w.close(1000, null); ended.complete(Unit) } }
        val ws = rex.connection.http.newWebSocket(RexConnection.request(rex.connection.baseUrl, "data", BYTES), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send((byteArrayOf(1) + Base64.getUrlDecoder().decode(ticket)).toByteString())
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!welcomed.isCompleted) { welcomed.complete(bytes.size == 32 && bytes[0] == 0x81.toByte()); return }
                synchronized(lock) {
                    if (bytes.size == 0) { theirsDone = true; runCatching { socket.shutdownOutput() }; finishIfBoth(webSocket); return }
                    // Writing here holds back the server's next message until the phone's side takes this one.
                    try { output.write(bytes.toByteArray()) } catch (_: IOException) { webSocket.cancel(); ended.complete(Unit) }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); welcomed.complete(false); ended.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { welcomed.complete(false); ended.complete(Unit) }
        })
        try {
            if (withTimeoutOrNull(10_000) { welcomed.await() } != true) return
            val input = socket.getInputStream()
            val buffer = ByteArray(32 * 1024)
            while (!ended.isCompleted) {
                val n = try { input.read(buffer) } catch (_: IOException) { -1 }
                if (n < 0) break
                // OkHttp fails a socket that queues more than 16 MiB, so wait for the queue to drain.
                while (ws.queueSize() > 1 shl 20 && !ended.isCompleted) delay(5)
                if (!ws.send(buffer.toByteString(0, n))) break
            }
            if (!ended.isCompleted) {
                ws.send(ByteString.EMPTY)
                synchronized(lock) { oursDone = true; finishIfBoth(ws) }
            }
            ended.await()
        } finally { ws.cancel() }
    }

    /** A fresh name for one connection's data source: 26 letters and digits, 130 random bits. */
    private fun connectionName(): String = String(CharArray(26) { NAME_CHARS[random.nextInt(NAME_CHARS.length)] })

    companion object {
        const val TUNNEL = "com.superlogical.tunnel"
        internal const val BYTES = "rex.data.bytes.v1"
        private val random = SecureRandom()
        private const val NAME_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        fun hostPort(host: String, port: Int) = if (':' in host) "[$host]:$port" else "$host:$port"
    }
}

internal suspend fun Rex.call(sessionId: String, blockId: String, method: String): JsonObject =
    connection.call(method, buildJsonObject { put("session_id", sessionId); put("block_id", blockId); put("args", JsonObject(emptyMap())) })
