@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

/** What changed in the folder a pane works in: the files, and one file's lines on top of them. */
@Composable
fun ChangesScreen(app: App, rex: Rex, sessionId: String, paneId: String, onBack: () -> Unit) {
    val link by rex.link.collectAsStateWithLifecycle()
    val sessions by rex.sessions.collectAsStateWithLifecycle()
    val folder = sessions?.firstOrNull { it.id == sessionId }?.panes?.firstOrNull { it.id == paneId }?.cwd
    val online = link is LinkState.Online
    // Null until the person picks: the server then shows whichever has something in it.
    var asked by rememberSaveable { mutableStateOf<Compare?>(null) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var changes by remember { mutableStateOf<Changes?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var wrap by remember { mutableStateOf(app.settings.wrapDiff) }
    var refreshing by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        if (folder == null) { if (sessions != null) problem = "This terminal has closed, or its folder isn't known."; return }
        val want = asked ?: changes?.compare
        try {
            val read = rex.changes(sessionId, paneId, folder, want)
            // Another comparison may have been picked meanwhile.
            if (asked == null || asked == read.compare) { changes = read; problem = null }
        } catch (e: IOException) {
            val why = e.message ?: "Check the connection and try again."
            if (changes != null && (want == null || changes?.compare == want)) snack.showSnackbar("Couldn't read the changes again. $why", duration = SnackbarDuration.Short)
            else problem = why
        }
    }
    val owner = LocalLifecycleOwner.current
    // Agents keep working, so coming back to the screen reads it again.
    LaunchedEffect(asked, online, folder, owner) { if (online) owner.repeatOnLifecycle(Lifecycle.State.STARTED) { load() } }

    ChangesContent(
        changes = changes, picked = asked ?: changes?.compare, problem = problem, online = online, refreshing = refreshing, snack = snack, file = file,
        onPick = { if (it != (asked ?: changes?.compare)) { problem = null; asked = it } },
        onRefresh = { if (!refreshing) { refreshing = true; scope.launch { try { problem = null; load() } finally { refreshing = false } } } },
        onFile = { file = it }, onBack = onBack, wrap = wrap, onWrap = { wrap = it; app.settings.wrapDiff = it },
    )
}

@Composable
fun ChangesContent(
    changes: Changes?,
    picked: Compare?,
    problem: String? = null,
    online: Boolean = true,
    refreshing: Boolean = false,
    snack: SnackbarHostState = remember { SnackbarHostState() },
    /** The path of the file on show, or null for the list. */
    file: String? = null,
    onPick: (Compare) -> Unit = {},
    onRefresh: () -> Unit = {},
    onFile: (String?) -> Unit = {},
    onBack: () -> Unit = {},
    /** Whether long lines wrap, rather than scroll sideways. */
    wrap: Boolean = false,
    onWrap: (Boolean) -> Unit = {},
) {
    var pull by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = file != null) { progress ->
        try { progress.collect { pull = it.progress }; onFile(null) } catch (_: CancellationException) {} finally { pull = 0f }
    }
    val files = rememberLazyListState()
    val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        AnimatedContent(file, label = "file", transitionSpec = {
            val way = if (targetState != null) 1 else -1
            (slideInHorizontally(slide) { way * it / 5 } + fadeIn(fade)) togetherWith (slideOutHorizontally(slide) { -way * it / 5 } + fadeOut(fade))
        }) { at ->
            Box(Modifier.graphicsLayer { if (at == file) { val k = 1f - pull * 0.08f; scaleX = k; scaleY = k; alpha = 1f - pull * 0.3f } }) {
                if (at == null) FileList(changes, picked, problem, online, refreshing, snack, files, onPick, onRefresh, onFile, onBack)
                else FileDiff(at, changes, problem, online, snack, wrap, onWrap) { onFile(null) }
            }
        }
    }
}

private val NAMES = listOf(Compare.Uncommitted to "Uncommitted", Compare.LastCommit to "Last commit", Compare.Branch to "Branch")

@Composable
private fun FileList(
    changes: Changes?, picked: Compare?, problem: String?, online: Boolean, refreshing: Boolean, snack: SnackbarHostState, list: LazyListState,
    onPick: (Compare) -> Unit, onRefresh: () -> Unit, onFile: (String) -> Unit, onBack: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = c.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Changes") },
                subtitle = {
                    val where = changes?.root?.ifBlank { null }?.let { listOfNotNull(it.substringAfterLast('/'), changes.branch).joinToString(" · ") }
                    Text(if (online) where.orEmpty() else "Offline, reconnecting", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                scrollBehavior = bar,
                colors = scrollingBarColors(),
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        val pull = rememberPullToRefreshState()
        PullToRefreshBox(
            refreshing, onRefresh, Modifier.fillMaxSize().padding(top = pad.calculateTopPadding()), pull,
            indicator = { PullToRefreshDefaults.LoadingIndicator(pull, refreshing, Modifier.align(Alignment.TopCenter)) },
        ) {
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = pad.calculateBottomPadding() + 24.dp)) {
                    item(key = "compare") { CompareButtons(picked, onPick) }
                    if (problem != null) {
                        item(key = "problem") { Say(R.drawable.ic_error, "Couldn't read the changes", problem) { FilledTonalButton(onRefresh, ButtonDefaults.shapes(), enabled = online) { Text("Try again") } } }
                        return@LazyColumn
                    }
                    if (changes == null || changes.compare != picked) { item(key = "wait") { Box(Modifier.fillParentMaxHeight(0.6f).fillMaxWidth(), Alignment.Center) { LoadingIndicator() } }; return@LazyColumn }
                    if (changes.files.isEmpty()) { item(key = "none") { nothing(changes).let { (title, text) -> Say(if (changes.problem == null) R.drawable.ic_check else R.drawable.ic_changes, title, text) } }; return@LazyColumn }
                    item(key = "sum") {
                        Column(Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 8.dp)) {
                            val n = changes.files.size
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(if (n == 1) "1 file" else "$n files", style = MaterialTheme.typography.titleSmallEmphasized, color = c.primary)
                                Counts(changes.added, changes.removed)
                            }
                            about(changes)?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    itemsIndexed(changes.files, key = { _, f -> "file ${f.path}" }) { i, f ->
                        SegmentedListItem(
                            onClick = { onFile(f.path) },
                            shapes = ListItemDefaults.segmentedShapes(i, changes.files.size),
                            modifier = Modifier.animateItem().padding(start = 16.dp, end = 16.dp, bottom = ListItemDefaults.SegmentedGap),
                            colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright, supportingContentColor = c.onSurfaceVariant),
                            supportingContent = {
                                // The end of a long path says more than its start.
                                Text(about(f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            },
                            trailingContent = { if (f.binary) Text("Binary", style = MaterialTheme.typography.labelLarge) else Counts(f.added, f.removed) },
                        ) { Text(f.name, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
                    }
                }
            }
    }
}

@Composable
private fun CompareButtons(picked: Compare?, onPick: (Compare) -> Unit) {
    val c = MaterialTheme.colorScheme
    // Large text doesn't fit three across, so the row scrolls instead of cutting the names.
    val large = LocalDensity.current.fontScale > 1.2f
    Row(
        (if (large) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(horizontal = 16.dp, vertical = 8.dp).then(if (large) Modifier else Modifier.fillMaxWidth()),
        Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        NAMES.forEachIndexed { i, (compare, name) ->
            ToggleButton(
                checked = picked == compare, onCheckedChange = { onPick(compare) },
                modifier = (if (large) Modifier else Modifier.weight(1f)).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                colors = ToggleButtonDefaults.colors(containerColor = c.surfaceBright, contentColor = c.onSurface),
                contentPadding = PaddingValues(horizontal = if (large) 20.dp else 8.dp),
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    NAMES.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private fun what(f: FileChange) = when (f.kind) {
    ChangeKind.Edited -> null
    ChangeKind.New -> "New"
    ChangeKind.Deleted -> "Deleted"
    ChangeKind.Renamed -> "Renamed from ${f.oldPath?.let { if (it.substringBeforeLast('/', "") == f.folder) it.substringAfterLast('/') else it }}"
}

/** What happened to a file, and where it is. A rename says where it was, which leaves no room for more. */
private fun about(f: FileChange) = if (f.kind == ChangeKind.Renamed) what(f).orEmpty() else listOfNotNull(what(f), f.folder.ifBlank { "Top folder" }).joinToString(" · ")

/** What the files are compared with, in words, where the button doesn't say it all. */
private fun about(c: Changes) = when (c.compare) {
    Compare.Uncommitted -> null
    Compare.LastCommit -> c.against
    Compare.Branch -> if (c.against?.startsWith("origin/") == true) "Everything not pushed to ${c.against}, committed or not" else "Everything since ${c.against}, committed or not"
}

private fun nothing(c: Changes): Pair<String, String> = when (c.problem) {
    NoChanges.NotARepository -> "Not a git repository" to "This terminal's folder isn't in one, so there is nothing to compare."
    NoChanges.NoMainBranch -> "No branch to compare with" to "This repository has no main or master branch, here or on origin, apart from the one checked out."
    NoChanges.NoCommits -> "No commits yet" to "Uncommitted shows the files so far."
    NoChanges.FolderGone -> "The folder is gone" to "This terminal's folder was moved or deleted."
    NoChanges.NoGit -> "Git isn't installed" to "The server needs git to show what changed."
    null -> when (c.compare) {
        Compare.Uncommitted -> "Nothing uncommitted" to "Every change here is committed."
        Compare.LastCommit -> "Nothing in it" to "The last commit changed no files."
        Compare.Branch -> "Nothing new" to "There are no changes since ${c.against}."
    }
}

@Composable
private fun Say(icon: Int, title: String, text: String, action: @Composable () -> Unit = {}) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Surface(Modifier.size(96.dp), MaterialShapes.Cookie9Sided.toShape(), MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(40.dp)) }
    }
    Text(title, Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(text, Modifier.padding(top = 8.dp, bottom = 16.dp).widthIn(max = 320.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    action()
}

/** Lines added and removed, such as +12 −3. */
private fun counts(added: Int, removed: Int, tints: DiffTints) = buildAnnotatedString {
    if (added > 0 || removed == 0) withStyle(SpanStyle(tints.addedInk)) { append("+$added") }
    if (added > 0 && removed > 0) append("  ")
    if (removed > 0) withStyle(SpanStyle(tints.removedInk)) { append("\u2212$removed") }
}

@Composable
private fun Counts(added: Int, removed: Int) {
    Text(
        counts(added, removed, diffTints()),
        Modifier.semantics { contentDescription = "$added added, $removed removed" }, style = MaterialTheme.typography.labelLarge, maxLines = 1,
    )
}

private sealed interface Entry {
    data class Gap(val lines: Int, val within: String) : Entry
    data class Line(val line: DiffLine) : Entry
}

@Composable
private fun FileDiff(path: String, changes: Changes?, problem: String?, online: Boolean, snack: SnackbarHostState, wrap: Boolean, onWrap: (Boolean) -> Unit, onBack: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val file = changes?.files?.firstOrNull { it.path == path }
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = c.surfaceContainer,
        topBar = {
            MediumFlexibleTopAppBar(
                // A long name takes two lines, and only the small bar, once scrolled, shortens it.
                title = {
                    val small = LocalTextStyle.current.fontSize <= MaterialTheme.typography.titleLarge.fontSize
                    Text(path.substringAfterLast('/'), maxLines = if (small) 1 else 2, overflow = if (small) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
                },
                subtitle = {
                    val tints = diffTints()
                    val about = when {
                        !online -> AnnotatedString("Offline, reconnecting")
                        file == null -> AnnotatedString("")
                        file.binary -> AnnotatedString(about(file))
                        else -> buildAnnotatedString { append(counts(file.added, file.removed, tints)); append("  \u00b7  "); append(about(file)) }
                    }
                    Text(about, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                actions = {
                    if (file != null && file.hunks.isNotEmpty()) Tip("Wrap long lines") {
                        IconToggleButton(
                            wrap, onWrap, IconButtonDefaults.toggleableShapes(),
                            colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = c.secondaryContainer, checkedContentColor = c.onSecondaryContainer),
                        ) { Icon(painterResource(if (wrap) R.drawable.ic_wrap_on else R.drawable.ic_wrap), "Wrap long lines") }
                    }
                },
                scrollBehavior = bar,
                colors = scrollingBarColors(),
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
            when {
                file == null && problem != null -> Say(R.drawable.ic_error, "Couldn't read the changes", problem)
                file == null && changes == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingIndicator() }
                file == null -> Say(R.drawable.ic_check, "No longer changed", "This file now matches what it was compared with.")
                file.binary -> Say(R.drawable.ic_file, "Not text", "This file's changes can't be shown as lines.")
                file.hunks.isEmpty() && file.cut -> Say(R.drawable.ic_file, "Too much to show here", "This comparison is very large, so this file's lines were left out.")
                file.hunks.isEmpty() -> Say(R.drawable.ic_file, "No lines changed", if (file.kind == ChangeKind.New || file.kind == ChangeKind.Deleted) "The file is empty." else "Only its name or permissions did.")
                else -> Lines(file, wrap, bar.state.collapsedFraction, pad.calculateBottomPadding())
            }
        }
    }
}

@Composable
private fun Lines(file: FileChange, wrap: Boolean, scrolled: Float, below: androidx.compose.ui.unit.Dp) {
    val c = MaterialTheme.colorScheme
    val tints = diffTints()
    val code = MaterialTheme.typography.bodySmall.copy(fontFamily = GoogleSansCode)
    val rows = remember(file) {
        buildList {
            file.hunks.forEachIndexed { i, h ->
                if (h.skipped > 0 || i > 0) add(Entry.Gap(h.skipped, h.within))
                h.lines.forEach { add(Entry.Line(it)) }
            }
        }
    }
    // As wide as the longest number, so the code lines up.
    val measurer = rememberTextMeasurer()
    val digits = remember(file) { file.hunks.maxOf { h -> h.lines.maxOf { it.number } }.toString().length }
    val cell = with(LocalDensity.current) { (measurer.measure("0".repeat(20), code).size.width / 20f).toSp() }
    val gutter = with(LocalDensity.current) { (cell * digits).toDp() + 1.dp }
    // Unwrapped, every line is as wide as the longest, so the whole file scrolls sideways as one.
    val longest = remember(file) { file.hunks.maxOf { h -> h.lines.maxOf { l -> l.text.sumOf { if (it.code >= 0x1100) 2L else 1L } } } }
    val across = rememberScrollState()
    val down = rememberLazyListState()
    // A panel like the terminal's. Its corners and the gap above flatten as the bar shrinks, so they never cut into code passing under it.
    val rest = 1f - scrolled.coerceIn(0f, 1f)
    val corner = 20.dp * rest
    BoxWithConstraints(Modifier.fillMaxSize().padding(start = 8.dp, end = 8.dp, top = 8.dp * rest).clip(RoundedCornerShape(topStart = corner, topEnd = corner)).background(c.surfaceBright)) {
        val view = maxWidth
        // The numbers and sign, two cells to spare, then the code.
        val wide = if (wrap) view else maxOf(view, gutter + 32.dp + with(LocalDensity.current) { (cell * (longest + 2f)).toDp() })
        // What stays put while the code moves under it.
        val pinned = if (wrap) Modifier else Modifier.zIndex(1f).graphicsLayer { translationX = across.value.toFloat() }
        LazyColumn(
            (if (wrap) Modifier else Modifier.horizontalScroll(across)).width(wide).fillMaxHeight(), down,
            contentPadding = PaddingValues(top = if (rows.first() is Entry.Line) 12.dp else 0.dp, bottom = below + 24.dp),
        ) {
            items(rows, contentType = { it is Entry.Gap }) { row ->
                when (row) {
                    is Entry.Gap -> Box(Modifier.fillMaxWidth().background(c.surfaceContainerHigh)) {
                        Text(
                            listOfNotNull(when (row.lines) { 0 -> null; 1 -> "1 line unchanged"; else -> "${row.lines} lines unchanged" }, row.within.ifBlank { null }).joinToString(" · ").ifBlank { "Further on" },
                            pinned.width(view).padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    is Entry.Line -> {
                        val l = row.line
                        val (ground, ink, sign) = when (l.kind) {
                            LineKind.Added -> Triple(tints.added, tints.addedInk, "+")
                            LineKind.Removed -> Triple(tints.removed, tints.removedInk, "\u2212")
                            LineKind.Same -> Triple(c.surfaceBright, c.onSurfaceVariant, " ")
                        }
                        val said = when (l.kind) { LineKind.Added -> "Added, line ${l.number}: "; LineKind.Removed -> "Removed, line ${l.number}: "; LineKind.Same -> "" } + l.text
                        Row(Modifier.fillMaxWidth().background(ground).clearAndSetSemantics { contentDescription = said }) {
                            Row(pinned.background(ground).padding(start = 8.dp, top = 1.dp, bottom = 1.dp)) {
                                Text(l.number.toString(), Modifier.width(gutter), style = code, color = ink, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
                                Text(sign, Modifier.padding(horizontal = 6.dp), style = code, color = ink)
                            }
                            // Wrapped lines keep their own indent, and a little more, so the code's shape survives.
                            val indent = (l.text.length - l.text.trimStart().length).coerceAtMost(16) + 2
                            Text(
                                l.text, Modifier.weight(1f).padding(end = 12.dp, top = 1.dp, bottom = 1.dp), color = c.onSurface, softWrap = wrap,
                                style = if (wrap) code.copy(textIndent = TextIndent(restLine = cell * indent)) else code,
                            )
                        }
                    }
                }
            }
            if (file.cut) item { Box(pinned.width(view)) { Say(R.drawable.ic_file, "The rest is too long to show here", "See it in full in a terminal, with git diff.") } }
        }
    }
}
