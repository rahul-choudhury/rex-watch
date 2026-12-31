package dev.rahul.rexwatch

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.MAX_UPLOAD_BYTES
import dev.rahul.rexwatch.core.Outgoing
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.RexException
import dev.rahul.rexwatch.core.Session
import dev.rahul.rexwatch.core.upload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/** What another app shared with this one: files, text, or both. */
data class Shared(val files: List<Uri>, val text: String?) {
    companion object {
        fun from(intent: Intent, ownPackage: String): Shared? {
            val uris = if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            // Only what the other app could read itself: a file path or this app's own provider
            // would have this app open its private files on another's word.
            val files = uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT && it.authority?.substringAfterLast('@')?.startsWith(ownPackage) == false }
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            return if (files.isEmpty() && text == null) null else Shared(files, text)
        }
    }
}

/** Files on their way to a pane. [total] is null while they are being read from the phone. */
data class Sending(
    val id: Long, val sessionId: String, val paneId: String, val count: Int, val name: String? = null,
    val sent: Long = 0, val total: Long? = null, val problem: String? = null,
    /** Held back until the person answers the agent's approval prompt, which would lose the files. */
    val held: Boolean = false,
)

/**
 * Sends files to terminals, one group at a time. It belongs to the app rather than a screen, so
 * turning the phone or going back to the session list doesn't stop a photo halfway.
 */
class Uploads(private val context: Context, private val scope: CoroutineScope, private val rex: () -> Rex?) {
    private val _all = MutableStateFlow<List<Sending>>(emptyList())
    val all: StateFlow<List<Sending>> = _all
    private class Work(val uris: List<Uri>, var ready: List<Outgoing>? = null, var job: Job? = null)
    private val work = HashMap<Long, Work>()
    private val turn = Mutex()
    private val room = File(context.cacheDir, "uploads")
    private var next = 0L

    // Copies a killed app left behind.
    init { room.deleteRecursively() }

    fun start(sessionId: String, paneId: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val id = next++
        work[id] = Work(uris)
        _all.update { it + Sending(id, sessionId, paneId, uris.size) }
        run(id)
    }

    /** Sends again after a failure. Only ever asked for by the person: a dropped connection can hide a success. */
    fun retry(id: Long) { if (work[id]?.job?.isActive != true) { change(id) { it.copy(problem = null, sent = 0, held = false) }; run(id) } }

    fun cancel(id: Long) {
        val w = work.remove(id)
        _all.update { all -> all.filterNot { it.id == id } }
        w?.job?.cancel()
        // The copies go once nothing is still reading or writing them.
        scope.launch { w?.job?.join(); withContext(Dispatchers.IO) { File(room, "$id").deleteRecursively() } }
    }

    fun cancelAll() = _all.value.forEach { cancel(it.id) }

    private fun change(id: Long, how: (Sending) -> Sending) = _all.update { all -> all.map { if (it.id == id) how(it) else it } }

    private fun run(id: Long) {
        val w = work[id] ?: return
        val to = _all.value.first { it.id == id }
        w.job = scope.launch {
            try {
                // Read them straight away: another app's permission to read a file doesn't last.
                val files = w.ready ?: withContext(Dispatchers.IO) { w.uris.mapIndexed { i, uri -> prepare(uri, File(room, "$id/$i")) } }.also { w.ready = it }
                change(id) { it.copy(name = files.first().name, total = files.sumOf { f -> f.file.length() }) }
                val server = rex() ?: throw IOException("No server is set up")
                fun asking(all: List<Session>?) = all?.any { s -> s.panes.any { it.id == to.paneId && it.lettersAnswer } } == true
                if (asking(server.sessions.value)) {
                    change(id) { it.copy(held = true) }
                    server.sessions.first { !asking(it) }
                    change(id) { it.copy(held = false) }
                }
                turn.withLock {
                    // Coming back from the camera or a picker, the connection may still be opening.
                    withTimeoutOrNull(30_000) { server.link.first { it is LinkState.Online } } ?: throw IOException("Can't reach the server. Check that Tailscale is on.")
                    server.upload(to.sessionId, to.paneId, files) { sent -> change(id) { it.copy(sent = sent) } }
                    // The prompt opened while they were on their way, so the agent never saw the paths.
                    if (server.lettersAnswer(to.sessionId, to.paneId)) throw IOException("Codex asked for approval and missed it. Answer that, then retry.")
                }
                cancel(id)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.w("Uploads", "Not sent", e); change(id) { it.copy(problem = explain(e)) } }
        }
    }

    private fun explain(e: Exception): String = when {
        e is RexException && e.code == "too_large" -> TOO_LARGE
        e is RexException && e.code == "method_not_found" -> "This Rex server is too old to take files. Update it."
        e is RexException && (e.code == "not_found" || e.code == "session_not_found") -> "This terminal has closed."
        e is SecurityException -> "The other app no longer lets it be read. Share it again."
        e is IOException && !e.message.isNullOrBlank() -> e.message!!.trimEnd('.').replaceFirstChar { it.uppercase() } + "."
        else -> "The file couldn't be read."
    }

    /** Copies one file into the app's own space, since its size must be known exactly before sending. */
    private suspend fun prepare(uri: Uri, folder: File): Outgoing {
        folder.mkdirs()
        val resolver = context.contentResolver
        // Some apps share a file but fail when asked about it. It can still be sent, under a plain name.
        val listed = runCatching { resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        val type = runCatching { resolver.getType(uri) }.getOrNull()
        val name = fileName(listed, type)
        val copy = File(folder, "file")
        (resolver.openInputStream(uri) ?: throw IOException("The file couldn't be read")).use { input ->
            copy.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024); var size = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer); if (n < 0) break
                    size += n
                    if (size > MAX_UPLOAD_BYTES) throw IOException(TOO_LARGE)
                    out.write(buffer, 0, n)
                }
            }
        }
        // The camera's photo was only ever for this.
        if (uri.authority == authority(context)) resolver.delete(uri, null, null)
        val phoneOnly = type in PHONE_IMAGES || name.substringAfterLast('.', "").lowercase() in setOf("heic", "heif", "avif")
        return if (phoneOnly) toJpeg(copy, name) else Outgoing(name, copy)
    }

    /** Agents can't open the formats some phones save photos in, so those go as JPEG. */
    private fun toJpeg(from: File, name: String): Outgoing {
        val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(from)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > MAX_SIDE) d.setTargetSize((info.size.width.toLong() * MAX_SIDE / longest).toInt().coerceAtLeast(1), (info.size.height.toLong() * MAX_SIDE / longest).toInt().coerceAtLeast(1))
        }
        val to = File(from.parentFile, "jpeg")
        to.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        image.recycle(); from.delete()
        return Outgoing(name.substringBeforeLast('.') + ".jpg", to)
    }

    companion object {
        private const val TOO_LARGE = "Rex takes files up to 100 MB each."
        private const val MAX_SIDE = 4096
        private val PHONE_IMAGES = setOf("image/heic", "image/heif", "image/avif", "image/heic-sequence", "image/heif-sequence")
        private fun authority(c: Context) = "${c.packageName}.photos"

        /** Agents go by a file's ending, so one without gets the ending its type has. */
        internal fun fileName(listed: String?, type: String?): String {
            val name = listed?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() } ?: if (type?.startsWith("image/") == true) "image" else "file"
            if ('.' in name.drop(1)) return name
            return MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { "$name.$it" } ?: name
        }

        /** An empty place for the camera app to write a photo to. */
        fun cameraTarget(c: Context): Uri {
            val folder = File(c.cacheDir, "camera").apply { mkdirs() }
            // Photos asked for and never taken.
            folder.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
            return FileProvider.getUriForFile(c, authority(c), File(folder, "photo-${System.currentTimeMillis()}.jpg"))
        }
    }
}
