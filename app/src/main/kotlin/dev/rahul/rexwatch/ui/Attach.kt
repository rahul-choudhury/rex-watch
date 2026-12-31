@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.Sending
import dev.rahul.rexwatch.Shared
import dev.rahul.rexwatch.Uploads
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.Pane
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.Session
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The ways to pick what to attach. */
class Attach(val photos: () -> Unit = {}, val camera: () -> Unit = {}, val files: () -> Unit = {})

/** Opens Android's own pickers and camera, which need no permission, and hands over what was picked. */
@Composable
fun rememberAttach(onPicked: (List<Uri>) -> Unit): Attach {
    val context = LocalContext.current
    val picked by rememberUpdatedState(onPicked)
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
    // Saved, because Android may drop this app while the camera is open.
    var target by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken -> if (taken) target?.let { picked(listOf(it)) }; target = null }
    return remember(photos, files, camera) {
        fun open(block: () -> Unit) = try { block() } catch (_: ActivityNotFoundException) { Toast.makeText(context, "No app on this phone can do that", Toast.LENGTH_SHORT).show() }
        Attach(
            photos = { open { photos.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) } },
            camera = { open { val to = Uploads.cameraTarget(context); target = to; camera.launch(to) } },
            files = { open { files.launch(arrayOf("*/*")) } },
        )
    }
}

@Composable
internal fun AttachButton(attach: Attach, enabled: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton({ open = true }, IconButtonDefaults.shapes(), enabled = enabled) { Icon(painterResource(R.drawable.ic_attach), "Attach") }
    if (open) AttachSheet(attach) { open = false }
}

/** Picks where the files come from. It slides away before Android's own picker or camera opens. */
@Composable
private fun AttachSheet(attach: Attach, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf(false) }
    fun pick(from: () -> Unit) {
        if (picked) return
        picked = true
        scope.launch { try { sheet.hide() } finally { onDismiss() }; from() }
    }
    ModalBottomSheet(onDismiss, sheetState = sheet, containerColor = c.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            Text("Attach", Modifier.padding(start = 8.dp, end = 8.dp, bottom = 20.dp), style = MaterialTheme.typography.titleLarge)
            val ways = listOf(
                Triple("Photos", R.drawable.ic_image, attach.photos),
                Triple("Camera", R.drawable.ic_camera, attach.camera),
                Triple("Files", R.drawable.ic_file, attach.files),
            )
            ways.forEachIndexed { i, (name, icon, from) ->
                SegmentedListItem(
                    onClick = { pick(from) },
                    shapes = ListItemDefaults.segmentedShapes(i, ways.size),
                    modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap),
                    colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright),
                    leadingContent = { Icon(painterResource(icon), null) },
                ) { Text(name, maxLines = 1) }
            }
        }
    }
}

/** Files on their way, or why they didn't get there, above the keys. */
@Composable
internal fun UploadRow(s: Sending, onCancel: () -> Unit, onRetry: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val failed = s.problem != null
    val what = if (s.count == 1) s.name ?: "file" else "${s.count} files"
    Surface(
        Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp).fillMaxWidth(), RoundedCornerShape(20.dp),
        if (failed) c.errorContainer else c.secondaryContainer, if (failed) c.onErrorContainer else c.onSecondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(when { failed -> "Couldn't send $what"; s.held -> "Waiting to send $what"; else -> "Sending $what" }, style = MaterialTheme.typography.bodyMediumEmphasized, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                val total = s.total
                if (failed) Text(s.problem.orEmpty(), style = MaterialTheme.typography.bodySmall)
                else if (s.held) Text("Goes once you've answered Codex", style = MaterialTheme.typography.bodySmall)
                else if (total == null || total == 0L || s.sent == 0L) LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp))
                else {
                    Text("${Formatter.formatShortFileSize(context, s.sent)} of ${Formatter.formatShortFileSize(context, total)}", style = MaterialTheme.typography.bodySmall)
                    LinearWavyProgressIndicator({ s.sent.toFloat() / total }, Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp))
                }
            }
            if (failed) TextButton(onRetry, ButtonDefaults.shapes(), colors = ButtonDefaults.textButtonColors(contentColor = c.onErrorContainer)) { Text("Retry") }
            IconButton(onCancel, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), if (failed) "Dismiss" else "Cancel") }
        }
    }
}

/** Picks which agent gets what another app shared. */
@Composable
fun ShareScreen(app: App, rex: Rex, onBack: () -> Unit, onSent: (Pane) -> Unit) {
    val shared by app.shared.collectAsStateWithLifecycle()
    val sessions by rex.sessions.collectAsStateWithLifecycle()
    val link by rex.link.collectAsStateWithLifecycle()
    // Android dropped the app meanwhile, and what was shared with it.
    val gone = remember { app.shared.value == null }
    LaunchedEffect(gone) { if (gone) onBack() }
    ShareContent(shared, sessions, link, serverName(rex.connection.baseUrl), onBack, onRetry = { rex.connection.retryNow() }) { pane ->
        val s = app.shared.value ?: return@ShareContent
        app.shared.value = null
        app.uploads.start(pane.sessionId, pane.id, s.files)
        s.text?.let { t -> app.drafts.update { it + (pane.id to t) } }
        onSent(pane)
    }
}

@Composable
fun ShareContent(shared: Shared?, sessions: List<Session>?, link: LinkState, server: String, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onPick: (Pane) -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection), containerColor = c.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Send to") },
                subtitle = {
                    val n = shared?.files?.size ?: 0
                    Text(when { n == 1 -> "1 file"; n > 1 -> "$n files"; else -> "Text" })
                },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                scrollBehavior = bar,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surfaceContainer, scrolledContainerColor = c.surfaceContainer),
            )
        },
    ) { pad ->
        val offline = link as? LinkState.Offline
        if (sessions == null && offline == null) { Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) { LoadingIndicator() }; return@Scaffold }
        // Agents before shells, the ones that want the person first, as on Home.
        val rows = sessions.orEmpty().flatMap { s -> s.panes.map { s to it } }.sortedWith(compareBy({ it.second.agent == "Shell" }, { it.second.activity }))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, pad.calculateTopPadding() + 8.dp, 16.dp, pad.calculateBottomPadding() + 16.dp)) {
            if (offline != null) item(key = "offline") { Offline(server, offline.reason, onRetry, Modifier.padding(bottom = 16.dp)) }
            else if (rows.isEmpty()) item(key = "empty") { Text("Nothing is running on $server. Start a session first, then share again.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant) }
            itemsIndexed(rows, key = { _, r -> r.second.id }) { i, (s, p) ->
                SegmentedListItem(
                    onClick = { onPick(p) }, enabled = offline == null,
                    shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                    modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap),
                    colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright, supportingContentColor = c.onSurfaceVariant),
                    leadingContent = { StatusMark(p.activity) },
                    supportingContent = { Text(headline(p), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                ) { Text(s.label, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
