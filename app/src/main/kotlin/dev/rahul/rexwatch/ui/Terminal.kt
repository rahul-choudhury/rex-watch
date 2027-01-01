@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import kotlinx.coroutines.delay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.AnimationState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.core.content.res.ResourcesCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.Sending
import dev.rahul.rexwatch.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

// Agents choose their colours for a dark terminal, so it stays dark in either theme.
private val Paper = Color(0xFF111416)
private val Ink = Color(0xFFE1E3E3)

/** The keys a phone keyboard lacks, in the order agents ask for them. Text only where no icon says it. */
private sealed class KeyCap(val key: Key, val label: String) {
    class Glyph(key: Key, label: String, val icon: Int) : KeyCap(key, label)
    class Word(key: Key, label: String, val word: String) : KeyCap(key, label)
    /** Held down, it presses again and again, as on a keyboard. Only keys where that is wanted. */
    val repeats: Boolean get() = key in REPEATING
}

private val REPEATING = setOf(Key.Backspace, Key.Up, Key.Down, Key.Left, Key.Right)

private val KEYS = listOf(
    KeyCap.Word(Key.Escape, "Escape", "Esc"),
    KeyCap.Glyph(Key.Up, "Up", R.drawable.ic_key_up),
    KeyCap.Glyph(Key.Down, "Down", R.drawable.ic_key_down),
    KeyCap.Glyph(Key.Enter, "Return", R.drawable.ic_key_enter),
    KeyCap.Word(Key.Interrupt, "Control C, interrupt", "Ctrl C"),
    KeyCap.Glyph(Key.Tab, "Tab", R.drawable.ic_key_tab),
    KeyCap.Glyph(Key.ShiftTab, "Shift Tab", R.drawable.ic_key_shift_tab),
    KeyCap.Glyph(Key.Left, "Left", R.drawable.ic_key_left),
    KeyCap.Glyph(Key.Right, "Right", R.drawable.ic_key_right),
    KeyCap.Glyph(Key.Backspace, "Backspace", R.drawable.ic_key_backspace),
)

@Composable
fun TerminalScreen(rex: Rex, sessionId: String, paneId: String, onBack: () -> Unit, app: App? = null, onChanges: () -> Unit = {}, onPane: (String) -> Unit) {
    val pane = remember(paneId) { LivePane(rex, sessionId, paneId) }
    val current by pane.screen.collectAsStateWithLifecycle()
    val elsewhere by pane.sizedElsewhere.collectAsStateWithLifecycle()
    val serverColumns by pane.columns.collectAsStateWithLifecycle()
    // The last screen each pane showed: the one leaving keeps its text as it slides away, and a pane
    // opened again shows where it was until its own screen arrives.
    val seen = remember(sessionId) { mutableStateMapOf<String, Screen>() }
    LaunchedEffect(current) { if (current !== Screen.Empty) seen[paneId] = current }
    val screen = if (current === Screen.Empty) seen[paneId] ?: current else current
    val sessions by rex.sessions.collectAsStateWithLifecycle()
    val link by rex.link.collectAsStateWithLifecycle()
    val session = sessions?.firstOrNull { it.id == sessionId }
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var draft by rememberSaveable(paneId) { mutableStateOf("") }
    // Text shared from another app waits in the message field, to be read over before it's sent.
    val handed by (app?.drafts ?: remember { MutableStateFlow(emptyMap()) }).collectAsStateWithLifecycle()
    LaunchedEffect(handed[paneId]) {
        val text = handed[paneId] ?: return@LaunchedEffect
        draft = if (draft.isBlank()) text else "$draft\n$text"
        app?.drafts?.update { it - paneId }
    }
    val sending by (app?.uploads?.all ?: remember { MutableStateFlow(emptyList()) }).collectAsStateWithLifecycle()
    var closed by remember(paneId) { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var addingTab by remember { mutableStateOf(false) }
    var startingTab by remember { mutableStateOf<String?>(null) }
    var closingTab by remember { mutableStateOf<Tab?>(null) }
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(pane, owner) {
        // Only while on screen: leaving hands the terminal back to the desktop's size.
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { try { pane.run() } catch (_: RexException) { closed = true } }
    }
    fun attempt(block: suspend () -> Unit) = scope.launch {
        try { block() } catch (e: IOException) { snack.showSnackbar("Not sent. ${e.message ?: "Check the connection and try again."}") }
    }
    /** Moves to the tab beside it, then closes it, with a minute to change your mind. */
    fun closeTab(tab: Tab) {
        val panes = session?.panes.orEmpty()
        val at = panes.indexOfFirst { it.id == paneId }
        val next = (panes.drop(at + 1) + panes.take(at).reversed()).firstOrNull { p -> tab.panes.none { it.id == p.id } } ?: return
        val back = paneId
        scope.launch {
            try {
                pane.keepAttached()
                rex.closeTab(sessionId, tab.id)
                onPane(next.id)
            } catch (e: IOException) { snack.showSnackbar("Couldn't close the tab. ${e.message ?: "Try again."}"); return@launch }
            if (snack.showSnackbar("Closed ${tabName(tab)}", "Undo", withDismissAction = false, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                try { rex.undoClose(); onPane(back) }
                catch (e: IOException) { snack.showSnackbar("Couldn't bring it back. ${e.message ?: "It may be gone for good."}") }
            }
        }
    }

    TerminalContent(
        session = session, paneId = paneId, screen = screen, link = link, closed = closed, snack = snack, seen = seen,
        sizedElsewhere = if (elsewhere) serverColumns else null, onFitHere = { attempt { pane.fitHere() } },
        draft = draft, onDraft = { draft = it },
        sending = sending.filter { it.paneId == paneId },
        attach = app?.let { a -> rememberAttach { uris -> a.uploads.start(sessionId, paneId, uris) } },
        onCancelUpload = { app?.uploads?.cancel(it) }, onRetryUpload = { app?.uploads?.retry(it) },
        onSend = { val text = draft; attempt { pane.submit(text); draft = "" } },
        onKey = { attempt { pane.press(it) } },
        onFit = pane::fit, onWheel = pane::wheel, onHistory = pane::wantHistory, onBack = onBack, onChanges = onChanges, onPane = onPane, onRename = { renaming = true },
        onNewTab = { addingTab = true },
        onCloseTab = {
            val tab = session?.tabs?.firstOrNull { t -> t.panes.any { it.id == paneId } }
            if (tab != null) { if (tab.panes.size > 1 || tab.panes.any { it.running }) closingTab = tab else closeTab(tab) }
        },
        onCopy = {
            val text = screen.lines.indices.joinToString("\n") { screen.lineText(it).trimEnd() }.trim('\n')
            clipboard.setPrimaryClip(ClipData.newPlainText("Terminal", text))
            // Android 13+ confirms a copy itself; a snackbar would say it twice.
        },
    )
    val folder = session?.panes?.firstOrNull { it.id == paneId }?.cwd
    if (addingTab) NewTabSheet(folder, startingTab, onDismiss = { if (startingTab == null) addingTab = false }) { command ->
        if (startingTab == null) {
            startingTab = command
            scope.launch {
                try { val made = rex.addTab(sessionId, Launch(folder, command)); addingTab = false; onPane(made.id) }
                catch (e: IOException) { addingTab = false; snack.showSnackbar("Couldn't open the tab. ${e.message ?: "Try again."}") }
                finally { startingTab = null }
            }
        }
    }
    closingTab?.let { tab ->
        val running = tab.panes.count { it.running }
        AlertDialog(
            onDismissRequest = { closingTab = null },
            icon = { Icon(painterResource(R.drawable.ic_close), null) },
            title = { Text("Close ${tabName(tab)}?") },
            text = {
                val what = when {
                    running == 1 -> "${tab.panes.first { it.running }.agent} is still running in it and will be stopped."
                    running > 1 -> "$running agents are still running in it and will be stopped."
                    else -> "Its ${tab.panes.size} panes close with it."
                }
                Text("$what You can undo this for about a minute.")
            },
            confirmButton = { TextButton({ closingTab = null; closeTab(tab) }, ButtonDefaults.shapes()) { Text("Close") } },
            dismissButton = { TextButton({ closingTab = null }, ButtonDefaults.shapes()) { Text("Cancel") } },
        )
    }
    if (renaming && session != null) RenameDialog(session, onDismiss = { renaming = false }) { name -> renaming = false; attempt { rex.rename(session.id, name) } }
}

@Composable
fun TerminalContent(
    session: Session?,
    paneId: String,
    screen: Screen,
    link: LinkState,
    closed: Boolean,
    draft: String,
    snack: SnackbarHostState = remember { SnackbarHostState() },
    onDraft: (String) -> Unit = {},
    onSend: () -> Unit = {},
    onKey: (Key) -> Unit = {},
    onFit: (Int, Int) -> Unit = { _, _ -> },
    onWheel: (Int) -> Unit = {},
    /** Whether the person is scrolling back through a shell's history, which then has to be read in full. */
    onHistory: (Boolean) -> Unit = {},
    onBack: () -> Unit = {},
    onChanges: () -> Unit = {},
    onPane: (String) -> Unit = {},
    onRename: () -> Unit = {},
    onNewTab: () -> Unit = {},
    onCloseTab: () -> Unit = {},
    onCopy: () -> Unit = {},
    seen: Map<String, Screen> = emptyMap(),
    /** The terminal's width when another client, such as the desktop, sets its size; null when this phone does. */
    sizedElsewhere: Int? = null,
    onFitHere: () -> Unit = {},
    /** Files on their way to this pane. */
    sending: List<Sending> = emptyList(),
    /** The ways to attach a file, or null where files can't be sent. */
    attach: Attach? = Attach(),
    onCancelUpload: (Long) -> Unit = {},
    onRetryUpload: (Long) -> Unit = {},
) {
    val here = session?.panes?.firstOrNull { it.id == paneId }
    val online = link is LinkState.Online
    val live = !closed && online
    var menu by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Scaffold(
        containerColor = c.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(session?.label ?: "Terminal", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                subtitle = {
                    Text(
                        when { closed -> "This terminal has closed"; link is LinkState.Offline -> "Offline, reconnecting"; !online -> "Connecting…"; else -> here?.let(::headline).orEmpty() },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                actions = {
                    if (here != null && here.activity != Activity.Idle) Box(Modifier.padding(end = 4.dp)) { StatusMark(here.activity, 28.dp) }
                    Tip("Changes") { IconButton(onChanges, IconButtonDefaults.shapes(), enabled = live) { Icon(painterResource(R.drawable.ic_changes), "Changes") } }
                    Box {
                        IconButton({ menu = true }, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_more), "More options") }
                        GroupedMenu(
                            menu, { menu = false },
                            listOfNotNull(
                                MenuAction("New tab", R.drawable.ic_add, online, onNewTab),
                                // The last tab is the session: closing that is Delete, on the home screen.
                                if ((session?.tabs?.size ?: 0) > 1) MenuAction("Close tab", R.drawable.ic_close, online, onCloseTab) else null,
                            ),
                            listOf(MenuAction("Copy text", R.drawable.ic_copy, onClick = onCopy), MenuAction("Rename session", R.drawable.ic_edit, onClick = onRename)),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surfaceContainer),
            )
        },
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { Composer(here, draft, live, onDraft, onSend, onKey, sending, attach, onCancelUpload, onRetryUpload) },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            val panes = session?.panes.orEmpty()
            if (panes.size > 1) PrimaryScrollableTabRow(
                panes.indexOfFirst { it.id == paneId }.coerceAtLeast(0), edgePadding = 16.dp, containerColor = c.surfaceContainer,
            ) {
                panes.forEach { p -> Tab(p.id == paneId, { onPane(p.id) }, text = { Text(p.agent, maxLines = 1) }) }
            }
            // Another client took the size: say so, and offer it back, rather than take it back unasked.
            // A moment's grace, because opening a pane briefly shows the size it had before.
            var showElsewhere by remember { mutableStateOf(false) }
            LaunchedEffect(sizedElsewhere != null) { if (sizedElsewhere == null) showElsewhere = false else { delay(600); showElsewhere = true } }
            AnimatedVisibility(showElsewhere && live, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                SizedElsewhere(onFitHere)
            }
            // The text size is the screen's, not each pane's: a pinch carries across tabs.
            var textSize by rememberSaveable { mutableFloatStateOf(12.5f) }
            val slide = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
            val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            // Only the terminal moves when switching tabs, towards the side of the tab picked; the bars stay put.
            AnimatedContent(paneId, label = "pane", transitionSpec = {
                val from = panes.indexOfFirst { it.id == initialState }; val to = panes.indexOfFirst { it.id == targetState }
                val way = if (to >= from) 1 else -1
                (slideInHorizontally(slide) { way * it / 5 } + fadeIn(fade)) togetherWith (slideOutHorizontally(slide) { -way * it / 5 } + fadeOut(fade))
            }) { id ->
                ScreenView(
                    if (id == paneId) screen else seen[id] ?: Screen.Empty, textSize, { textSize = it },
                    // Only the pane on show sizes or scrolls the terminal.
                    if (id == paneId) onFit else { _, _ -> }, if (id == paneId) onWheel else { _ -> },
                    Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(20.dp)),
                    wider = if (id == paneId) sizedElsewhere else null,
                    onHistory = if (id == paneId) onHistory else { _ -> },
                )
            }
        }
    }
}

/** Whether closing would stop something mid-task or waiting on the person. */
private val Pane.running: Boolean get() = activity == Activity.Working || activity == Activity.Blocked

/** How a tab is spoken of: "the Claude tab". */
private fun tabName(tab: Tab) = "the ${tab.panes.firstOrNull()?.agent ?: "terminal"} tab"

/** Picks what runs in a new tab of this session. It opens in the folder of the pane on show. */
@Composable
fun NewTabSheet(folder: String?, starting: String?, onDismiss: () -> Unit, onStart: (String) -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) { NewTabContent(folder, starting, onStart) }
}

@Composable
fun NewTabContent(folder: String?, starting: String?, onStart: (String) -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        Text("New tab", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleLarge)
        Text("In ${folder?.let(::shortPath) ?: "the home folder"}", Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Room for the progress bar is kept, so the list doesn't jump when a tab starts.
        Box(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 16.dp).offset(y = 8.dp)) {
            if (starting != null) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp)) {
            AGENTS.forEachIndexed { i, (command, name) ->
                SegmentedListItem(
                    onClick = { onStart(command) },
                    shapes = ListItemDefaults.segmentedShapes(i, AGENTS.size),
                    modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap),
                    colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright),
                ) { Text(name, maxLines = 1) }
            }
        }
    }
}

/** A quiet line above the terminal while another screen sets its size, with the way back. */
@Composable
private fun SizedElsewhere(onFitHere: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp).fillMaxWidth(), RoundedCornerShape(20.dp), c.secondaryContainer, c.onSecondaryContainer) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sized for another screen", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onFitHere, ButtonDefaults.shapes()) { Text("Fit to phone") }
        }
    }
}

/** Said while an agent's approval prompt would take a message's letters as its answer. */
@Composable
private fun AnswerWithKeys() {
    val c = MaterialTheme.colorScheme
    Surface(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp).fillMaxWidth(), RoundedCornerShape(20.dp), c.tertiaryContainer, c.onTertiaryContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("Answer Codex with the keys", style = MaterialTheme.typography.bodyMediumEmphasized)
            Text("Arrows to choose, Return to confirm, Esc for no. Messages and files wait until then.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Composer(here: Pane?, draft: String, live: Boolean, onDraft: (String) -> Unit, onSend: () -> Unit, onKey: (Key) -> Unit,
    sending: List<Sending>, attach: Attach?, onCancelUpload: (Long) -> Unit, onRetryUpload: (Long) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val c = MaterialTheme.colorScheme
    Column(Modifier.background(c.surfaceContainer).navigationBarsPadding().imePadding()) {
        sending.forEach { s -> key(s.id) { UploadRow(s, { onCancelUpload(s.id) }, { onRetryUpload(s.id) }) } }
        // Letters would answer the agent's prompt, so words wait and the keys do the answering.
        val asking = here?.lettersAnswer == true
        AnimatedVisibility(asking && live, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { AnswerWithKeys() }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
            KEYS.forEach { cap ->
                val source = remember { MutableInteractionSource() }
                val tap = if (cap.repeats) rememberHoldToRepeat(source) { onKey(cap.key) } else ({ haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap); onKey(cap.key) })
                when (cap) {
                    is KeyCap.Glyph -> FilledTonalIconButton(tap, IconButtonDefaults.shapes(), Modifier.size(48.dp), enabled = live, interactionSource = source) { Icon(painterResource(cap.icon), cap.label) }
                    is KeyCap.Word -> FilledTonalButton(tap, ButtonDefaults.shapes(), Modifier.height(48.dp), enabled = live, contentPadding = PaddingValues(horizontal = 16.dp), interactionSource = source) { Text(cap.word) }
                }
            }
        }
        Row(Modifier.padding(start = 12.dp, end = 8.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            TextField(
                draft, onDraft, Modifier.weight(1f).heightIn(min = 56.dp),
                placeholder = { Text(if (here != null) "Message ${here.agent}" else "Type here") },
                leadingIcon = attach?.let { { AttachButton(it, live && !asking) } },
                maxLines = 6, enabled = live, shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = c.surfaceContainerHighest, unfocusedContainerColor = c.surfaceContainerHighest, disabledContainerColor = c.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
                ),
                // A shell wants exact text; an agent reads sentences.
                keyboardOptions = KeyboardOptions(
                    capitalization = if (here?.status != null) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
                    autoCorrectEnabled = here?.status != null,
                ),
            )
            // Empty sends a bare Return, which is often what an agent's prompt wants.
            // A message sent before its files arrive would go without them, so it waits for them.
            FilledIconButton(onSend, IconButtonDefaults.shapes(), Modifier.size(56.dp), enabled = live && sending.none { it.problem == null && !it.held } && !(asking && draft.isNotEmpty())) {
                Icon(painterResource(if (draft.isEmpty()) R.drawable.ic_key_enter else R.drawable.ic_send), if (draft.isEmpty()) "Send Return" else "Send")
            }
        }
    }
}

/**
 * A key that repeats while held, as on a keyboard. A tap presses it once, on release, as any
 * button does. Held past the keyboard's own delay, it presses at once and then again and again,
 * faster the longer it is held, until let go; letting go then sends nothing more. A press that
 * turns into scrolling the key row is cancelled, and sends nothing. Returns the button's onClick.
 */
@Composable
private fun rememberHoldToRepeat(source: MutableInteractionSource, press: () -> Unit): () -> Unit {
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(press)
    // Set while a hold has been repeating, so the click that ends it isn't one press more.
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        var repeating: Job? = null
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> {
                    repeating?.cancel()
                    held = false
                    repeating = launch {
                        delay(REPEAT_AFTER_MS)
                        held = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        var gap = REPEAT_FIRST_GAP_MS
                        while (true) { current(); delay(gap); gap = (gap * 0.85).toLong().coerceAtLeast(REPEAT_FASTEST_GAP_MS) }
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> repeating?.cancel()
            }
        }
    }
    return { if (held) held = false else { haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap); current() } }
}

private const val REPEAT_AFTER_MS = 400L
private const val REPEAT_FIRST_GAP_MS = 90L
private const val REPEAT_FASTEST_GAP_MS = 35L

@Composable
private fun ScreenView(
    screen: Screen, size: Float, onSize: (Float) -> Unit, onFit: (Int, Int) -> Unit, onWheel: (Int) -> Unit,
    modifier: Modifier = Modifier, wider: Int? = null, onHistory: (Boolean) -> Unit = {},
) {
    val style = TextStyle(color = Ink, fontFamily = GoogleSansCode, fontSize = size.sp, lineHeight = (size * 1.32f).sp)
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val cell = remember(style) { measurer.measure("M".repeat(20), style).size.let { Size(it.width / 20f, it.height.toFloat()) } }
    val covered = rememberGlyphCheck(size)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }

    // Claude Code and other full-screen programs keep their history themselves: a swipe turns the wheel.
    val wheel = screen.wheelScrolls
    BoxWithConstraints(
        modifier.fillMaxSize().background(Paper).pointerInputZoom { onSize((size * it).coerceIn(8f, 22f)) }
            .then(if (wheel) Modifier.swipeToWheel(cell.height, onWheel) else Modifier)
    ) {
        val density = LocalDensity.current
        val inset = with(density) { 24.dp.toPx() }
        val columns = ((constraints.maxWidth - inset) / cell.width).toInt()
        // The tallest it has been: the keyboard sliding up must not make the program redraw.
        var tallest by remember(constraints.maxWidth, size) { mutableIntStateOf(0) }
        // Rows that fit inside the 12 dp padding above and below; counting it in cut the top row in half.
        val rows = ((constraints.maxHeight - with(density) { 24.dp.toPx() }) / cell.height).toInt()
        LaunchedEffect(columns, rows) { if (rows > tallest) tallest = rows; onFit(columns, tallest) }

        // Sized for a wider screen elsewhere: shrink it to fit the width on an exact grid rather than
        // let it run off the edge. What this phone asks for (above) still comes from the normal size.
        val shrink = wider?.takeIf { it > columns }?.let { columns.toFloat() / it } ?: 1f
        val drawStyle = remember(style, shrink) { if (shrink == 1f) style else style.copy(fontSize = (size * shrink).sp, lineHeight = (size * shrink * 1.32f).sp) }
        val drawCell = if (shrink == 1f) cell else Size((constraints.maxWidth - inset) / wider!!, cell.height * shrink)

        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, more) -> if (moving) follow = !more else if (!more) follow = true }
        }
        LaunchedEffect(screen, follow, constraints.maxHeight) { if (follow && screen.lines.isNotEmpty()) list.scrollToItem(screen.lines.lastIndex, Int.MAX_VALUE / 2) }
        // Scrolled back from the newest output: the shell's long history is read, and arrives above
        // what is on screen. Keep the person's place: move by the lines that came in above it.
        LaunchedEffect(follow, wheel) { onHistory(!follow && !wheel) }
        var before by remember { mutableStateOf(screen) }
        LaunchedEffect(screen) {
            val old = before; before = screen
            val grew = screen.lines.size - old.lines.size
            if (!follow && grew > 0 && sameEnd(old, screen)) list.scrollToItem(list.firstVisibleItemIndex + grew, list.firstVisibleItemScrollOffset)
        }

        val lineHeight = with(density) { drawCell.height.toDp() }
        LazyColumn(
            Modifier.fillMaxSize().semantics { contentDescription = screen.lines.indices.joinToString("\n") { screen.lineText(it) }.trimEnd() },
            list, contentPadding = PaddingValues(12.dp, 12.dp), userScrollEnabled = !wheel,
        ) {
            items(screen.lines.size) { i ->
                val cursor = if (i == screen.cursorLine) screen.cursorColumn else null
                val line = screen.lines[i]
                val runs = remember(line, cursor, drawStyle, drawCell) { layOut(line, cursor, drawStyle, drawCell, measurer, covered) }
                Canvas(Modifier.fillMaxWidth().height(lineHeight)) { runs.forEach { it.draw(this) } }
            }
        }
        if (!follow && !wheel) SmallFloatingActionButton({ follow = true; scope.launch { list.scrollToItem(screen.lines.lastIndex.coerceAtLeast(0)) } }, Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
            Icon(painterResource(R.drawable.ic_down), "Jump to the latest output")
        }
    }
}

/** Whether two reads of a screen end with the same lines, so that one only has more history above. */
private fun sameEnd(a: Screen, b: Screen): Boolean {
    val n = minOf(5, a.lines.size)
    return n > 0 && (1..n).all { a.lineText(a.lines.size - it) == b.lineText(b.lines.size - it) }
}

/** Whether the terminal face has a glyph; anything else comes from a fallback font of another width. */
@Composable
private fun rememberGlyphCheck(size: Float): (String) -> Boolean {
    val context = LocalContext.current
    return remember {
        val paint = android.graphics.Paint().apply { typeface = ResourcesCompat.getFont(context, R.font.google_sans_code) }
        val known = HashMap<String, Boolean>()
        val check: (String) -> Boolean = { g -> known.getOrPut(g) { paint.hasGlyph(g) } }
        check
    }
}

private fun cells(cp: Int): Int = cellWidth(cp)

/** One piece of a line, already measured, at its exact cell. */
private class Run(val x: Float, val width: Float, val layout: TextLayoutResult?, val bg: Color?, val cell: Size, val centre: Boolean) {
    fun draw(scope: DrawScope) = with(scope) {
        bg?.let { drawRect(it, Offset(x, 0f), Size(width, cell.height)) }
        layout?.let {
            // A fallback glyph sits centred in its cells, so the grid never drifts whatever its own width.
            val dx = if (centre) (width - it.size.width) / 2f else 0f
            drawText(it, topLeft = Offset(x + dx, 0f))
        }
    }
}

/**
 * Lays a line out on a strict cell grid. Text the face covers goes in runs, which keeps it fast;
 * a fallback or wide glyph gets cells of its own. The cursor is drawn as an inverted cell.
 */
private fun layOut(line: List<Span>, cursor: Int?, base: TextStyle, cell: Size, measurer: TextMeasurer, covered: (String) -> Boolean): List<Run> {
    val runs = ArrayList<Run>()
    var col = 0
    fun styleOf(st: Style, invert: Boolean): Pair<TextStyle, Color?> {
        var fg = st.fg?.let { Color(it) } ?: Ink
        var bg = st.bg?.let { Color(it) }
        if (st.inverse != invert) { val was = fg; fg = bg ?: Paper; bg = was }
        if (st.dim) fg = fg.copy(alpha = 0.6f)
        return base.copy(
            color = fg, fontWeight = if (st.bold) FontWeight.Bold else null, fontStyle = if (st.italic) FontStyle.Italic else null,
            textDecoration = TextDecoration.combine(listOfNotNull(TextDecoration.Underline.takeIf { st.underline }, TextDecoration.LineThrough.takeIf { st.strike })),
        ) to bg
    }
    fun emit(text: String, startCol: Int, width: Int, st: Style, alone: Boolean) {
        if (width == 0 && text.isBlank()) return
        val (ts, bg) = styleOf(st, invert = cursor != null && cursor in startCol until startCol + width)
        val layout = if (text.isBlank()) null else measurer.measure(text, ts, softWrap = false, maxLines = 1)
        runs += Run(startCol * cell.width, width * cell.width, layout, bg, cell, centre = alone)
    }
    for (span in line) {
        val text = span.text
        val run = StringBuilder()
        var runStart = col
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            val g = text.substring(i, i + n)
            // Combining marks and joiners stay with what they modify.
            var j = i + n
            while (j < text.length && cells(text.codePointAt(j)) == 0) j += Character.charCount(text.codePointAt(j))
            val cluster = text.substring(i, j)
            val w = cells(cp).coerceAtLeast(1)
            val plain = w == 1 && covered(g) && col != cursor
            if (plain) {
                if (run.isEmpty()) runStart = col
                run.append(cluster)
            } else {
                if (run.isNotEmpty()) { emit(run.toString(), runStart, col - runStart, span.style, false); run.clear() }
                emit(cluster, col, w, span.style, alone = true)
            }
            col += w
            i = j
        }
        if (run.isNotEmpty()) emit(run.toString(), runStart, col - runStart, span.style, false)
    }
    // A cursor past the end of the text is an inverted blank cell.
    if (cursor != null && cursor >= col) runs += Run(cursor * cell.width, cell.width, null, Ink, cell, false)
    return runs
}

/**
 * Turns a vertical swipe into mouse-wheel notches, and a fling into more of them as it slows.
 * A slow drag moves one line per line the finger travels, so it stops where you mean; faster
 * swipes gain up to [MAX_GAIN] times that, like a trackpad. Dragging down goes back, as on a list.
 */
private fun Modifier.swipeToWheel(line: Float, onWheel: (Int) -> Unit) = pointerInput(line) {
    val decay = splineBasedDecay<Float>(this)
    val slow = 400.dp.toPx(); val fast = 2_000.dp.toPx()
    coroutineScope {
        var carry = 0f
        var fling: Job? = null
        val tracker = VelocityTracker()
        fun gain(speed: Float) = 1f + (MAX_GAIN - 1f) * ((kotlin.math.abs(speed) - slow) / (fast - slow)).coerceIn(0f, 1f)
        fun travel(dy: Float, speed: Float) {
            carry += dy * gain(speed)
            val n = (carry / line).toInt()
            if (n != 0) { carry -= n * line; onWheel(-n) }
        }
        detectVerticalDragGestures(
            onDragStart = { fling?.cancel(); carry = 0f; tracker.resetTracking() },
            onDragEnd = {
                val speed = tracker.calculateVelocity().y
                fling = launch {
                    var last = 0f
                    AnimationState(0f, speed).animateDecay(decay) { travel(value - last, velocity); last = value }
                }
            },
        ) { change, dy ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            travel(dy, tracker.calculateVelocity().y)
        }
    }
}

private const val MAX_GAIN = 3f


/** Zoom with two fingers, leaving one finger to scroll and select. */
private fun Modifier.pointerInputZoom(onZoom: (Float) -> Unit) = this.then(Modifier.pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } > 1) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) onZoom(zoom)
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
})
