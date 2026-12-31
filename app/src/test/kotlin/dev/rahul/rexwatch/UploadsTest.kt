package dev.rahul.rexwatch

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.rahul.rexwatch.core.*
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.TerminalContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File

/** What the app takes from other apps, and how it sends it on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class UploadsTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    private fun send(vararg uris: String, text: String? = null) = Intent(Intent.ACTION_SEND_MULTIPLE)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris.map(Uri::parse))).putExtra(Intent.EXTRA_TEXT, text)

    @Test fun onlyFilesTheOtherAppCouldReadAreTaken() {
        val own = "dev.rahul.rexwatch"
        val got = Shared.from(send("content://media/1", "file:///data/data/$own/shared_prefs/settings.xml", "content://$own.photos/camera/a.jpg", "content://0@$own.photos/camera/a.jpg"), own)
        assertEquals(listOf(Uri.parse("content://media/1")), got?.files)
        assertNull(Shared.from(send("file:///etc/hosts"), own))
        assertEquals("a link", Shared.from(send(text = "a link"), own)?.text)
        assertEquals(1, Shared.from(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/2")), own)?.files?.size)
    }

    @Test fun filesKeepTheirNamesAndGainAnEnding() {
        shadowOf(android.webkit.MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("png", "image/png")
        assertEquals("a b.txt", Uploads.fileName("a b.txt", "text/plain"))
        assertEquals("shot.png", Uploads.fileName("shot", "image/png"))
        assertEquals("image.png", Uploads.fileName(null, "image/png"))
        assertEquals("c.txt", Uploads.fileName("../b/c.txt", null))
    }

    @Test fun aShareOpensThePicker() {
        val shared = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example/1"))
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java, shared).create()
        assertEquals(1, app.shared.value?.files?.size)
        app.shared.value = null
        // Reopened from Recents, Android hands over the same intent again.
        org.robolectric.Robolectric.buildActivity(MainActivity::class.java, Intent(shared).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).create()
        assertNull(app.shared.value)
    }

    private fun sendButton(sending: List<Sending>, s: Session = Sample.sessions.first(), draft: String = "hi") {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dynamic = false) { TerminalContent(s, s.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = draft, sending = sending) } }
        compose.mainClock.advanceTimeBy(500)
    }
    @Test fun aMessageWaitsForItsFiles() { sendButton(listOf(Sending(1, "s", "p", 1))); compose.onNodeWithContentDescription("Send").assertIsNotEnabled() }
    @Test fun aFailedUploadDoesNotBlockTheMessage() { sendButton(listOf(Sending(1, "s", "p", 1, problem = "No."))); compose.onNodeWithContentDescription("Send").assertIsEnabled() }

    /** The sheet goes first, then Android's picker opens. */
    @Test fun pickingAWayToAttachOpensIt() {
        val opened = mutableListOf<String>()
        compose.setContent { RexTheme(dynamic = false) { dev.rahul.rexwatch.ui.AttachButton(dev.rahul.rexwatch.ui.Attach({ opened += "photos" }, { opened += "camera" }, { opened += "files" }), enabled = true) } }
        for (way in listOf("Photos", "Camera", "Files")) {
            compose.onNodeWithContentDescription("Attach").performClick()
            compose.onNodeWithText(way).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(way).assertDoesNotExist()
        }
        assertEquals(listOf("photos", "camera", "files"), opened)
    }

    @Test fun aMessageWaitsForCodexsApproval() {
        sendButton(emptyList(), Sample.codexAsking)
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Attach").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Return").assertIsEnabled()
    }
    @Test fun anEmptyReturnStillAnswersCodex() { sendButton(emptyList(), Sample.codexAsking, draft = ""); compose.onNodeWithContentDescription("Send Return").assertIsEnabled() }

    /** Picked files, as the photo picker hands them over, all the way into a terminal. Needs REX_TEST_URL. */
    @Test fun pickedFilesReachTheTerminal() {
        val url = System.getenv("REX_TEST_URL").orEmpty()
        assumeTrue(url.startsWith("http://127.0.0.1:"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rex = Rex(RexConnection(url, scope), scope)
        fun until(what: String, state: () -> Any? = { "" }, test: () -> Boolean) {
            val end = System.nanoTime() + 15_000_000_000
            while (!test()) { assertTrue("timed out: $what ${state()}", System.nanoTime() < end); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        }
        try {
            rex.start()
            val pane = runBlocking { withTimeout(15_000) { rex.link.first { it is LinkState.Online }; rex.create("picked", Launch("/tmp", "cat")) } }
            val view = LivePane(rex, pane.sessionId, pane.id).apply { fit(300, 20) }
            scope.launch { view.run() }
            val uploads = Uploads(app, CoroutineScope(SupervisorJob() + Dispatchers.Main)) { rex }
            val good = Uri.parse("content://media/external/7"); val lost = Uri.parse("content://media/external/8")
            shadowOf(app.contentResolver).registerInputStreamSupplier(good) { ByteArrayInputStream(ByteArray(400_000) { 7 }) }
            shadowOf(app.contentResolver).registerInputStreamSupplier(lost) { throw SecurityException("no longer") }

            uploads.start(pane.sessionId, pane.id, listOf(good))
            until("sent", { uploads.all.value }) { uploads.all.value.isEmpty() }
            until("typed") { view.screen.value.let { s -> s.lines.indices.any { "/uploads/" in s.lineText(it) && s.lineText(it).trimEnd().endsWith("/file") } } }
            val path = view.screen.value.let { s -> s.lines.indices.map { s.lineText(it).trim() }.first { "/uploads/" in it } }
            assertEquals(400_000, File(path).length())

            // The camera's photo goes too, and isn't kept on the phone.
            val photo = Uploads.cameraTarget(app)
            app.contentResolver.openOutputStream(photo)!!.use { it.write(ByteArray(90)) }
            uploads.start(pane.sessionId, pane.id, listOf(photo))
            until("camera", { uploads.all.value }) { uploads.all.value.isEmpty() }
            assertEquals(0, File(app.cacheDir, "camera").listFiles()!!.size)

            // A format agents can't open arrives as JPEG. Android goes by the content, so a PNG stands in.
            val heic = File(app.cacheDir, "camera/shot.heic")
            heic.outputStream().use { android.graphics.Bitmap.createBitmap(64, 32, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            uploads.start(pane.sessionId, pane.id, listOf(androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.photos", heic)))
            until("converted", { uploads.all.value }) { uploads.all.value.isEmpty() }
            fun shown() = view.screen.value.let { s -> s.lines.indices.joinToString("") { s.lineText(it).trimEnd() } }
            until("jpeg typed", ::shown) { "/shot.jpg" in shown() }

            uploads.start(pane.sessionId, pane.id, listOf(good, lost))
            until("failed") { uploads.all.value.singleOrNull()?.problem != null }
            assertEquals("The other app no longer lets it be read. Share it again.", uploads.all.value.single().problem)
            // Asked to try again once it can be read, it goes.
            shadowOf(app.contentResolver).registerInputStreamSupplier(lost) { ByteArrayInputStream(ByteArray(3)) }
            uploads.retry(uploads.all.value.single().id)
            until("retried") { uploads.all.value.isEmpty() }
            until("cleaned up") { File(app.cacheDir, "uploads").listFiles().isNullOrEmpty() }

            // At Codex's approval prompt the files wait, and go once it is answered.
            fun say(status: String) = "printf '\\033]7501;$status\\033\\\\'"
            val codex = runBlocking { rex.create("asks", Launch("/tmp", "${say("state=blocked:app=codex:kind=permission")}; read -r x; ${say("state=working:app=codex")}; cat")) }
            fun asking() = rex.sessions.value.orEmpty().flatMap { it.panes }.any { it.id == codex.id && it.lettersAnswer }
            until("asking") { asking() }
            uploads.start(codex.sessionId, codex.id, listOf(good))
            until("held", { uploads.all.value }) { uploads.all.value.singleOrNull()?.held == true }
            runBlocking { LivePane(rex, codex.sessionId, codex.id).press(Key.Enter) }
            until("sent after the answer", { uploads.all.value }) { uploads.all.value.isEmpty() }
            runBlocking { rex.delete(pane.sessionId); rex.delete(codex.sessionId) }
        } finally { rex.connection.stop(); scope.cancel() }
    }
}
