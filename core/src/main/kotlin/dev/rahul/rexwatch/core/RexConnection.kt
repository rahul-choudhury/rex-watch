package dev.rahul.rexwatch.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

sealed interface LinkState {
    data object Connecting : LinkState
    data object Online : LinkState
    data class Offline(val reason: String) : LinkState
}

class RexException(val code: String, message: String) : IOException(message)

/** One event from the server, unwrapped from its session envelope when it has one. */
data class RexEvent(val type: String, val sessionId: String?, val payload: JsonObject)

/**
 * The control connection to a Rex server (`rex.control.v1`), kept open and reopened with backoff.
 * A request is never resent by itself: the server may have run it before the connection dropped,
 * and typing something twice is worse than reporting a failure.
 */
class RexConnection(
    val baseUrl: String,
    private val scope: CoroutineScope,
    val http: OkHttpClient = defaultHttp(),
    /** What other clients call this one, such as the phone's model. */
    private val label: String? = null,
) {
    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state

    private val eventQueue = Channel<RexEvent>(Channel.UNLIMITED)
    val events: Flow<RexEvent> = eventQueue.receiveAsFlow()

    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile private var socket: WebSocket? = null
    @Volatile private var reconnectToken: String? = null
    /** This client's ID, from the latest welcome. It stays the same across reconnects of one client. */
    @Volatile var clientId: String? = null; private set
    private var loop: Job? = null

    /** Opens the connection. [onReady] runs after every (re)connect, before the state is Online. */
    fun start(onReady: suspend () -> Unit) {
        if (loop != null) return
        loop = scope.launch {
            var backoff = MIN_BACKOFF_MS
            while (true) {
                _state.value = LinkState.Connecting
                val closed = CompletableDeferred<String>()
                val opened = CompletableDeferred<Unit>()
                val ws = http.newWebSocket(request(baseUrl, "control"), listener(opened, closed))
                val reason = try {
                    withTimeout(CONNECT_TIMEOUT_MS) { opened.await() }
                    socket = ws
                    onReady()
                    _state.value = LinkState.Online
                    wake.tryReceive()
                    backoff = MIN_BACKOFF_MS
                    closed.await()
                } catch (e: CancellationException) {
                    if (!closed.isCompleted && !isTimeout(e)) { ws.close(1000, null); throw e }
                    "timed out"
                } catch (e: IOException) {
                    e.message ?: "connection failed"
                }
                // Stopped as the socket closed: a new loop may already own what follows.
                if (!isActive) { ws.cancel(); return@launch }
                socket = null
                ws.cancel()
                failPending(reason)
                _state.value = LinkState.Offline(reason)
                // A network that just came may need a moment more, so being woken starts the waits short again.
                val woken = withTimeoutOrNull(backoff) { wake.receive() } != null
                backoff = if (woken) MIN_BACKOFF_MS else (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    private fun isTimeout(e: CancellationException) = e is kotlinx.coroutines.TimeoutCancellationException

    /**
     * Retry now rather than after the backoff, such as when the app returns or a network appears.
     * During an attempt it counts for after it, since that one may be waiting on the network that went.
     */
    fun retryNow() { if (_state.value !is LinkState.Online) wake.trySend(Unit) }

    /** After the network changes: an open connection may be dead without either side knowing, so ask it something. */
    fun check() {
        val ws = socket ?: return
        scope.launch {
            val alive = try { withTimeoutOrNull(CHECK_TIMEOUT_MS) { call("client.list") } != null } catch (_: RexException) { true } catch (_: IOException) { false }
            if (!alive) ws.cancel()
        }
    }

    fun stop() {
        loop?.cancel(); loop = null
        socket?.close(1000, null); socket = null
        failPending("closed")
    }

    suspend fun call(method: String, payload: JsonObject = JsonObject(emptyMap())): JsonObject {
        val ws = socket ?: throw IOException("not connected")
        val id = ids.incrementAndGet().toString()
        val reply = CompletableDeferred<JsonObject>()
        pending[id] = reply
        try {
            val sent = ws.send(buildJsonObject {
                put("type", "request"); put("id", id); put("method", method); put("payload", payload)
            }.toString())
            if (!sent) throw IOException("not connected")
            return withTimeoutOrNull(CALL_TIMEOUT_MS) { reply.await() } ?: throw IOException("Rex did not answer")
        } finally {
            pending.remove(id)
        }
    }

    private fun failPending(reason: String) {
        pending.values.forEach { it.completeExceptionally(IOException(reason)) }
    }

    private fun hello() = buildJsonObject {
        put("type", "hello"); put("api_revision", API_REVISION)
        reconnectToken?.let { put("reconnect_token", it) }
        putJsonObject("client") {
            put("kind", "app"); put("platform", "other"); put("name", "rex-android"); put("version", "0.1")
            label?.takeIf { it.isNotBlank() }?.let { put("label", it.take(64)) }
        }
    }.toString()

    private fun listener(opened: CompletableDeferred<Unit>, closed: CompletableDeferred<String>) =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(hello()) }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
                when (msg.str("type")) {
                    "welcome" -> {
                        reconnectToken = msg.obj("client")?.str("reconnect_token")
                        clientId = msg.obj("client")?.str("id") ?: clientId
                        opened.complete(Unit)
                    }
                    "response" -> {
                        val reply = pending[msg.str("id")] ?: return
                        val error = msg.obj("error")
                        if (error != null) {
                            reply.completeExceptionally(RexException(error.str("code").orEmpty(), error.str("message") ?: "request failed"))
                        } else reply.complete(msg.obj("payload") ?: JsonObject(emptyMap()))
                    }
                    "event" -> unwrap(msg.obj("payload") ?: return)?.let { eventQueue.trySend(it) }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null); finish(reason.ifBlank { "closed ($code)" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                finish(if (response?.code == 403) REFUSED else t.message ?: "connection failed")

            private fun finish(reason: String) {
                opened.completeExceptionally(IOException(reason)); closed.complete(reason)
            }
        }

    private fun unwrap(event: JsonObject): RexEvent? {
        val type = event.str("type") ?: return null
        val body = event.obj("payload") ?: JsonObject(emptyMap())
        if (type != "session_event") return RexEvent(type, body.str("session_id"), body)
        val inner = body.obj("event") ?: return null
        return RexEvent(inner.str("type") ?: return null, body.str("session_id"), inner.obj("payload") ?: JsonObject(emptyMap()))
    }

    companion object {
        const val API_REVISION = 31
        /** The reason given when the server answers but turns this device away. */
        const val REFUSED = "Rex refused this device"
        private const val CHECK_TIMEOUT_MS = 5_000L
        private const val MIN_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val CALL_TIMEOUT_MS = 20_000L
        internal val json = Json { ignoreUnknownKeys = true }

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(45, TimeUnit.SECONDS)
            .build()

        internal fun request(baseUrl: String, kind: String, protocol: String = if (kind == "control") "rex.control.v1" else "rex.data.terminal.v1"): Request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/$kind")
            .header("Sec-WebSocket-Protocol", protocol)
            .build()
    }
}
