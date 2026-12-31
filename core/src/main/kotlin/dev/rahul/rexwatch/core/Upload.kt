package dev.rahul.rexwatch.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.UUID

/** The most one file may hold. The server enforces it too; knowing it here saves copying a file only to be refused. */
const val MAX_UPLOAD_BYTES = 100L shl 20

/** A file to send, under the [name] the server should give it. */
data class Outgoing(val name: String, val file: File)

/**
 * Copies [files] to the machine a terminal runs on. Rex then types their paths into the terminal,
 * in order, as if they had been dropped there, which is how agents are handed images and files.
 *
 * It is all or nothing: the paths are typed only once every file has arrived, and a batch that
 * fails leaves nothing behind. [onSent] hears how many bytes have left the phone in all.
 */
suspend fun Rex.upload(sessionId: String, paneId: String, files: List<Outgoing>, onSent: (Long) -> Unit = {}) {
    val batch = UUID.randomUUID().toString()
    // The server takes files only from a client attached to the session, so leaving the terminal mustn't detach.
    uploadsIn.merge(sessionId, 1, Int::plus)
    try {
        connection.call("session.attach", buildJsonObject { put("session_id", sessionId) })
        var before = 0L
        files.forEachIndexed { i, f ->
            val size = f.file.length()
            val ticket = terminal(sessionId, paneId, "upload_begin", buildJsonObject {
                put("ref", "upload:${UUID.randomUUID()}"); put("name", f.name); put("size", size)
                if (files.size > 1) { put("batch", batch); put("index", i); put("count", files.size) }
            }).str("ticket") ?: throw IOException("Rex gave no ticket")
            send(ticket, f.file) { onSent(before + it) }
            before += size
        }
    } finally { uploadsIn.computeIfPresent(sessionId) { _, n -> if (n > 1) n - 1 else null } }
}

/** One file's bytes over its own data connection. An empty message ends our side; the server closes with 1000 once it has the file. */
private suspend fun Rex.send(ticket: String, file: File, onSent: (Long) -> Unit) = withContext(Dispatchers.IO) {
    val welcomed = CompletableDeferred<Boolean>()
    // Null when the server took the file, otherwise why it didn't.
    val ended = CompletableDeferred<String?>()
    val ws = connection.http.newWebSocket(RexConnection.request(connection.baseUrl, "data", Forwards.BYTES), object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send((byteArrayOf(1) + Base64.getUrlDecoder().decode(ticket)).toByteString())
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!welcomed.isCompleted) welcomed.complete(bytes.size == 32 && bytes[0] == 0x81.toByte())
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            finish(if (code == 1000) null else reason.ifBlank { "Rex stopped it ($code)" })
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = finish(t.message ?: "The connection dropped")
        private fun finish(problem: String?) { ended.complete(problem); welcomed.complete(false) }
    })
    try {
        val ready = withTimeoutOrNull(15_000) { welcomed.await() }
        if (ready != true) throw IOException(if (ended.isCompleted) ended.await() ?: "Rex closed the upload" else "Rex did not answer")
        var sent = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (!ended.isCompleted) {
                ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                // Little is queued at once, so progress is what has really left and cancelling is prompt.
                while (ws.queueSize() > 256 * 1024 && !ended.isCompleted) { delay(10); onSent(sent - ws.queueSize()) }
                if (!ws.send(buffer.toByteString(0, n))) break
                sent += n
                onSent((sent - ws.queueSize()).coerceAtLeast(0))
            }
        }
        ws.send(ByteString.EMPTY)
        // The last of it can still be leaving the phone, so wait as long as it keeps moving.
        var left = ws.queueSize(); var still = 0
        while (!ended.isCompleted) {
            withTimeoutOrNull(500) { ended.await() }
            val now = ws.queueSize()
            if (now == left) still++ else { still = 0; left = now }
            onSent((sent - now).coerceAtLeast(0))
            if (still > 60) throw IOException("Rex did not answer")
        }
        ended.await()?.let { throw IOException(it) }
        onSent(sent)
    } finally { ws.cancel() }
}
