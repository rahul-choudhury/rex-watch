@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.core.*
import kotlinx.coroutines.launch
import java.io.IOException

/** The command Rex runs, and the name people know it by. An empty command is the login shell. */
val AGENTS = listOf("claude" to "Claude", "codex" to "Codex", "pi" to "pi", "" to "Shell")

@Composable
fun NewSessionScreen(app: App, rex: Rex, onBack: () -> Unit, onCreated: (Pane) -> Unit) {
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var agent by remember { mutableStateOf(app.settings.agent) }
    var filter by remember { mutableStateOf("") }
    var starting by remember { mutableStateOf<String?>(null) }
    var folders by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(rex) { folders = try { rex.projects(app.settings.roots) } catch (_: IOException) { emptyList() } }

    NewSessionContent(
        agent = agent, onAgent = { agent = it }, filter = filter, onFilter = { filter = it },
        folders = folders, starting = starting, snack = snack, onBack = onBack,
        onStart = { folder ->
            if (starting == null) {
                starting = folder ?: "~"
                app.settings.agent = agent
                scope.launch {
                    try {
                        val label = folder?.trimEnd('/')?.substringAfterLast('/')?.ifBlank { null } ?: agent.ifBlank { "shell" }
                        onCreated(rex.create(label, Launch(folder, agent)))
                    } catch (e: IOException) { snack.showSnackbar("Couldn't start it. ${e.message ?: "Try again."}") } finally { starting = null }
                }
            }
        },
    )
}

@Composable
fun NewSessionContent(
    agent: String,
    filter: String,
    folders: List<String>?,
    starting: String?,
    snack: SnackbarHostState = remember { SnackbarHostState() },
    onAgent: (String) -> Unit = {},
    onFilter: (String) -> Unit = {},
    onBack: () -> Unit = {},
    onStart: (String?) -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val typed = filter.trim()
    val path = typed.takeIf { it.startsWith("/") || it.startsWith("~") }
    val shown = folders?.filter { typed.isEmpty() || it.contains(typed, ignoreCase = true) }.orEmpty()
    Scaffold(
        containerColor = c.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text("New session") },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surfaceContainer),
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            Text("Start", Modifier.padding(start = 32.dp, top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmallEmphasized, color = c.primary)
            Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                AGENTS.forEachIndexed { i, (command, name) ->
                    // Nothing greys out while a session starts: the progress bar says so, and taps wait.
                    ToggleButton(
                        checked = agent == command, onCheckedChange = { if (starting == null) onAgent(command) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                        // On this toned ground the default unchecked fill vanishes; the bright card tone keeps the group visible.
                        colors = ToggleButtonDefaults.colors(containerColor = c.surfaceBright, contentColor = c.onSurface),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            AGENTS.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                    ) { Text(name, maxLines = 1) }
                }
            }
            Text("In", Modifier.padding(start = 32.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmallEmphasized, color = c.primary)
            TextField(
                filter, onFilter, Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                placeholder = { Text("Find a project, or type a path") }, singleLine = true,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                trailingIcon = { if (filter.isNotEmpty()) IconButton({ onFilter("") }, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_close), "Clear") } },
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = c.surfaceContainerHighest, unfocusedContainerColor = c.surfaceContainerHighest,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { (path ?: shown.singleOrNull())?.let(onStart) }),
            )
            Box(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 16.dp)) {
                if (starting != null) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            if (folders == null) {
                Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingIndicator() }
                return@Column
            }
            // Typed paths first, then matching projects, then home: one segmented group.
            val rows = buildList {
                path?.let { add(Triple(it, "Open $it", "Type any folder on the server")) }
                shown.forEach { add(Triple(it, it.trimEnd('/').substringAfterLast('/'), shortPath(it.substringBeforeLast('/')))) }
                if (typed.isEmpty()) add(Triple(null, "Home folder", "~"))
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 24.dp)) {
                if (rows.isEmpty()) item {
                    Text("No project matches \u201c$typed\u201d. Type a path starting with / or ~ to open any folder.",
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
                }
                itemsIndexed(rows, key = { _, r -> r.first ?: "~home" }) { i, (folder, name, where) ->
                    SegmentedListItem(
                        onClick = { onStart(folder) },
                        shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                        modifier = Modifier.animateItem().padding(bottom = ListItemDefaults.SegmentedGap),
                        colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright, supportingContentColor = c.onSurfaceVariant),
                        leadingContent = { Icon(painterResource(if (folder == null) R.drawable.ic_home else R.drawable.ic_folder), null) },
                        supportingContent = { Text(where, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    ) { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}
