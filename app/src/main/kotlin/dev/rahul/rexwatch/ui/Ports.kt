@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

/** One of this phone's forwards, with what the server says about it. */
data class PhoneForward(val local: LocalForward, val sessionLabel: String, val connections: Int)

/** Reads "3000", "db:5432" or "[::1]:8080" as a host and port on the server; null if it isn't one. */
fun parseTarget(text: String): Pair<String, Int>? {
    val t = text.trim().removePrefix("http://").removePrefix("https://").substringBefore('/')
    val (host, port) = when {
        t.startsWith("[") -> t.substringAfter('[').substringBefore(']') to t.substringAfter("]:", "")
        t.count { it == ':' } == 1 -> t.substringBefore(':') to t.substringAfter(':')
        else -> "localhost" to t
    }
    val n = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return host.ifBlank { "localhost" } to n
}

@Composable
fun PortsScreen(app: App, rex: Rex, onBack: () -> Unit) {
    val link by rex.link.collectAsStateWithLifecycle()
    val sessions by rex.sessions.collectAsStateWithLifecycle()
    val local by rex.forwards.local.collectAsStateWithLifecycle()
    var forwards by remember { mutableStateOf<List<Forward>?>(null) }
    var open by remember { mutableStateOf<List<OpenPort>?>(null) }
    var busy by remember { mutableStateOf(emptySet<String>()) }
    var adding by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf<Forward?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val server = serverName(rex.connection.baseUrl)
    val online = link is LinkState.Online

    suspend fun reload() {
        try { forwards = rex.forwards.all(); open = rex.forwards.openPorts() } catch (_: IOException) {}
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(online, owner) {
        // Connection counts change and agents start servers, so look again every few seconds while on screen.
        if (online) owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { reload(); delay(3_000) } }
    }

    fun browse(f: LocalForward) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, f.url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { scope.launch { snack.showSnackbar("No app here opens web pages") } }
    }
    fun forward(key: String, sessionId: String, host: String, port: Int) {
        if (key in busy) return
        busy = busy + key
        scope.launch {
            try {
                val f = rex.forwards.open(sessionId, host, port)
                reload()
                if (snack.showSnackbar("Forwarding to localhost:${f.localPort}", "Open", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) browse(f)
            } catch (e: IOException) { snack.showSnackbar("Couldn't forward port $port. ${e.message ?: "Try again."}") }
            finally { busy = busy - key }
        }
    }
    fun stop(f: Forward) {
        busy = busy + f.id
        scope.launch {
            try { rex.forwards.close(f.sessionId, f.id); reload() }
            catch (e: IOException) { snack.showSnackbar("Couldn't stop it. ${e.message ?: "Try again."}") }
            finally { busy = busy - f.id }
        }
    }

    val labels = sessions.orEmpty().associate { it.id to it.label }
    val mine = local.map { l ->
        val known = forwards?.firstOrNull { it.id == l.id }
        PhoneForward(l, labels[l.sessionId] ?: known?.sessionLabel.orEmpty(), known?.connections ?: 0)
    }
    PortsContent(
        server = server, link = link, path = rememberPath(app, rex), onRetry = { rex.connection.retryNow() }, mine = mine,
        others = forwards?.filterNot { f -> f.mine || local.any { it.id == f.id } },
        listening = open?.filterNot { p -> local.any { it.sessionId == p.sessionId && it.port == p.port } },
        canAdd = !sessions.isNullOrEmpty(), busy = busy, snack = snack, onBack = onBack,
        onOpen = ::browse,
        onStopMine = { p -> stop(Forward(p.local.id, p.local.sessionId, p.sessionLabel, true, "", null, null, true, 0)) },
        onForward = { p -> forward("${p.sessionId} ${p.port}", p.sessionId, p.address.ifBlank { "localhost" }.let { if (it == "0.0.0.0") "127.0.0.1" else if (it == "::") "::1" else it }, p.port) },
        onStopOther = { f -> if (f.ownerName == null) stop(f) else stopping = f },
        onAdd = { adding = true },
    )

    if (adding) AddForwardDialog(server, onDismiss = { adding = false }) { host, port ->
        adding = false
        // A typed port has no terminal of its own: its forward is kept in the first session.
        sessions?.firstOrNull()?.let { forward("typed $host $port", it.id, host, port) }
    }
    stopping?.let { f ->
        AlertDialog(
            onDismissRequest = { stopping = null },
            icon = { Icon(painterResource(R.drawable.ic_close), null) },
            title = { Text("Stop ${f.ownerName}'s forward?") },
            text = { Text("${f.ownerName} will lose its way through to ${f.target}. Anything connected through it is cut off. This can't be undone.") },
            confirmButton = { TextButton({ stopping = null; stop(f) }, ButtonDefaults.shapes()) { Text("Stop") } },
            dismissButton = { TextButton({ stopping = null }, ButtonDefaults.shapes()) { Text("Cancel") } },
        )
    }
}

@Composable
fun PortsContent(
    server: String,
    link: LinkState,
    mine: List<PhoneForward>,
    others: List<Forward>?,
    listening: List<OpenPort>?,
    canAdd: Boolean = true,
    path: Path = Path(),
    onRetry: () -> Unit = {},
    busy: Set<String> = emptySet(),
    snack: SnackbarHostState = remember { SnackbarHostState() },
    onBack: () -> Unit = {},
    onOpen: (LocalForward) -> Unit = {},
    onStopMine: (PhoneForward) -> Unit = {},
    onForward: (OpenPort) -> Unit = {},
    onStopOther: (Forward) -> Unit = {},
    onAdd: () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val list = rememberLazyListState()
    val online = link is LinkState.Online
    val view = rememberView(link, loaded = others != null && listening != null, path)
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = c.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Ports") },
                subtitle = { Text(when { online -> "Forwarded from $server"; view == View.Disconnected -> "Not connected"; else -> "Connecting to $server…" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                scrollBehavior = bar,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surfaceContainer, scrolledContainerColor = c.surfaceContainer),
            )
        },
        floatingActionButton = {
            if (online && canAdd) SmallExtendedFloatingActionButton(
                text = { Text("Forward a port") }, icon = { Icon(painterResource(R.drawable.ic_add), null) },
                onClick = onAdd, expanded = !list.canScrollBackward,
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        WhenConnected(view, server, link, path, onRetry, pad) {
            if (others == null || listening == null) {
                Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) {
                    LoadingIndicator()
                }
                return@WhenConnected
            }
            LazyColumn(
                Modifier.fillMaxSize(), list,
                contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 104.dp),
            ) {
                if (mine.isEmpty() && others.isEmpty() && listening.isEmpty()) item(key = "empty") { NothingYet(server, canAdd, Modifier.animateItem()) }
                group("phone", "On this phone", mine, { it.local.id }) { p, shapes ->
                    PortRow(
                        shapes, headline = "localhost:${p.local.localPort}",
                        supporting = listOfNotNull("To ${Forwards.hostPort(p.local.host, p.local.port)} on $server", p.sessionLabel.ifBlank { null }, connections(p.connections)).joinToString(" · "),
                        onClick = { onOpen(p.local) },
                        trailing = { Stop(p.local.id in busy, "Stop forwarding localhost:${p.local.localPort}") { onStopMine(p) } },
                        highlight = true,
                    )
                }
                group("listening", "Listening on $server", listening, { "${it.sessionId} ${it.port}" }) { p, shapes ->
                    val key = "${p.sessionId} ${p.port}"
                    PortRow(
                        shapes, headline = "Port ${p.port}",
                        supporting = "${p.program ?: "A program"} in ${p.sessionLabel}",
                        onClick = { onForward(p) },
                        trailing = { if (key in busy) LoadingIndicator(Modifier.size(40.dp)) else Text("Forward", style = MaterialTheme.typography.labelLarge, color = c.primary) },
                    )
                }
                group("others", "From other devices", others, { it.id }) { f, shapes ->
                    val owner = f.ownerName
                    PortRow(
                        shapes,
                        headline = when {
                            !f.dial -> "Port ${f.target.substringAfterLast(':')} on $server"
                            owner == null -> f.listen ?: f.target
                            else -> "${f.listen ?: "A port"} on $owner"
                        },
                        supporting = if (owner == null) "Not in use: the device that made it has gone. To ${f.target} · ${f.sessionLabel}"
                            else listOfNotNull(if (f.dial) "To ${f.target}" else "To ${f.listen ?: "a port"} on $owner", f.sessionLabel, connections(f.connections)).joinToString(" · "),
                        trailing = { Stop(f.id in busy, "Stop this forward") { onStopOther(f) } },
                    )
                }
            }
        }
    }
}

private fun connections(n: Int) = when (n) { 0 -> null; 1 -> "1 connection"; else -> "$n connections" }

private fun <T> LazyListScope.group(key: String, title: String, rows: List<T>, id: (T) -> String, row: @Composable (T, ListItemShapes) -> Unit) {
    if (rows.isEmpty()) return
    item(key = key) {
        Text(title, Modifier.animateItem().padding(start = 16.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
    }
    itemsIndexed(rows, key = { _, r -> "$key ${id(r)}" }) { i, r ->
        Box(Modifier.animateItem().padding(bottom = ListItemDefaults.SegmentedGap)) { row(r, ListItemDefaults.segmentedShapes(i, rows.size)) }
    }
}

@Composable
private fun PortRow(
    shapes: ListItemShapes,
    headline: String,
    supporting: String,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
    highlight: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val colors = ListItemDefaults.segmentedColors(
        containerColor = if (highlight) c.primaryContainer else c.surfaceBright,
        contentColor = if (highlight) c.onPrimaryContainer else c.onSurface,
        supportingContentColor = if (highlight) c.onPrimaryContainer else c.onSurfaceVariant,
    )
    val leading = @Composable { Icon(painterResource(R.drawable.ic_ports), null) }
    val below = @Composable { Text(supporting, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    val title = @Composable { Text(headline, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    // Another device's forward can only be stopped, so its row doesn't answer a tap.
    if (onClick == null) SegmentedListItem(shapes = shapes, colors = colors, leadingContent = leading, trailingContent = trailing, supportingContent = below, content = title)
    else SegmentedListItem(onClick = onClick, shapes = shapes, colors = colors, leadingContent = leading, trailingContent = trailing, supportingContent = below, content = title)
}

@Composable
private fun Stop(working: Boolean, label: String, onClick: () -> Unit) {
    if (working) LoadingIndicator(Modifier.size(40.dp))
    else IconButton(onClick, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), label) }
}

@Composable
private fun NothingYet(server: String, canAdd: Boolean, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(top = 48.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(Modifier.size(96.dp), MaterialShapes.Cookie9Sided.toShape(), MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_ports), null, Modifier.size(40.dp)) }
    }
    Text("Nothing listening on $server", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(
        if (canAdd) "When a program in one of your sessions starts a server, its port shows up here, ready to open on this phone."
        else "Start a session first. A forward is kept in one of your sessions.",
        Modifier.padding(top = 8.dp).widthIn(max = 320.dp),
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
    )
}

@Composable
private fun AddForwardDialog(server: String, onDismiss: () -> Unit, onForward: (String, Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val target = parseTarget(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Forward a port") },
        text = {
            OutlinedTextField(
                text, { text = it.take(260) }, Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text("Port on $server") }, placeholder = { Text("3000") }, singleLine = true,
                supportingText = { Text("Or a host and port that $server can reach, such as db:5432") },
                isError = text.isNotBlank() && target == null,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { target?.let { onForward(it.first, it.second) } }),
            )
        },
        confirmButton = { TextButton({ target?.let { onForward(it.first, it.second) } }, ButtonDefaults.shapes(), enabled = target != null) { Text("Forward") } },
        dismissButton = { TextButton(onDismiss, ButtonDefaults.shapes()) { Text("Cancel") } },
    )
}
