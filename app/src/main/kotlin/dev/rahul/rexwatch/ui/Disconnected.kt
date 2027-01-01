@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings.ACTION_WIRELESS_SETTINGS
import android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.Network
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.RexConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Where the way from the phone to the server is broken, as far as the phone can tell. */
enum class Break { Internet, Tailscale, Server }

/** The way to the server: what the phone is on, and whether the server is on a tailnet. */
data class Path(val network: Network = Network(internet = true, vpn = true), val tailnet: Boolean = true) {
    val broken: Break get() = when {
        !network.internet -> Break.Internet
        tailnet && !network.vpn -> Break.Tailscale
        else -> Break.Server
    }
    /** The phone can see for itself that the server is out of reach, without waiting for an attempt to fail. */
    val hopeless: Boolean get() = broken != Break.Server
}

/** Tailscale's names end in ts.net, and its addresses are 100.64.0.0/10. */
fun onTailnet(url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    val ip = host.split('.').map { it.toIntOrNull() }
    return host.endsWith(".ts.net") || (ip.size == 4 && ip[0] == 100 && (ip[1] ?: 0) in 64..127)
}

@Composable
fun rememberPath(app: App, rex: Rex): Path {
    val network by app.network.collectAsStateWithLifecycle()
    return Path(network, onTailnet(rex.connection.baseUrl))
}

/** What a screen that needs the server shows: its content, a wait, or why there is nothing to show. */
enum class View { Content, Connecting, Disconnected }

/**
 * Content that was loaded before is never left up as if it were live: a drop is given [GRACE_MS] to
 * mend, then the screen says so. Once it has, it stays that way through each new attempt, until one works.
 */
@Composable
fun rememberView(link: LinkState, loaded: Boolean, path: Path): View {
    val online = link is LinkState.Online
    var stale by remember { mutableStateOf(!online) }
    var failed by remember { mutableStateOf(link is LinkState.Offline) }
    LaunchedEffect(online) { if (online) stale = false else if (!stale) { delay(GRACE_MS); stale = true } }
    LaunchedEffect(link) { if (online) failed = false else if (link is LinkState.Offline) failed = true }
    return when {
        online -> View.Content
        path.hopeless -> View.Disconnected
        loaded && !stale -> View.Content
        failed || link is LinkState.Offline -> View.Disconnected
        else -> View.Connecting
    }
}

internal const val GRACE_MS = 2_500L

/** Fades between a screen's content and the reasons it can't be shown. */
@Composable
fun WhenConnected(view: View, server: String, link: LinkState, path: Path, onRetry: () -> Unit, pad: PaddingValues, content: @Composable () -> Unit) {
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(view, label = "view", transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }) { v ->
        when (v) {
            View.Content -> content()
            View.Connecting -> Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) { LoadingIndicator() }
            View.Disconnected -> Disconnected(server, link, path, onRetry, Modifier.padding(pad))
        }
    }
}

@Composable
private fun Disconnected(server: String, link: LinkState, path: Path, onRetry: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    // The reason is gone while the next attempt runs, and the words shouldn't change under the reader.
    var refused by remember { mutableStateOf(false) }
    LaunchedEffect(link) { if (link is LinkState.Offline) refused = link.reason == RexConnection.REFUSED }
    // Only an attempt the person asked for shows: the app's own go on quietly.
    var trying by remember { mutableStateOf(false) }
    val now by rememberUpdatedState(link)
    LaunchedEffect(trying) {
        if (!trying) return@LaunchedEffect
        delay(1_000)
        snapshotFlow { now }.first { it !is LinkState.Connecting }
        trying = false
    }
    val retry = { trying = true; onRetry() }
    val tailscale = remember { context.packageManager.getLaunchIntentForPackage(TAILSCALE) }

    val (title, text) = when (path.broken) {
        Break.Internet -> "You're offline" to "Your phone has no internet connection. Rex Watch reconnects by itself once it has one."
        Break.Tailscale -> "Tailscale is off" to "Your phone reaches $server through Tailscale. Turn it on, and Rex Watch reconnects by itself."
        Break.Server -> if (refused) "$server refused this phone" to "The server answered but didn't let this phone in. Check that Tailscale is signed in to the right account."
            else "$server isn't answering" to "Your phone is online, but the server doesn't respond. It may be off, or Rex may not be running on it."
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 24.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Route(server, path, trying)
            Text(title, Modifier.padding(top = 40.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
            Text(text, Modifier.padding(top = 12.dp).widthIn(max = 340.dp), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
            Column(Modifier.padding(top = 32.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                val again = if (trying) "Trying…" else "Try again"
                when {
                    path.broken == Break.Internet -> { Main("Internet settings") { context.openInternetSettings() }; Other(again, !trying, retry) }
                    path.broken == Break.Tailscale && tailscale != null -> { Main("Open Tailscale") { context.startActivity(tailscale) }; Other(again, !trying, retry) }
                    else -> {
                        Main(again) { if (!trying) retry() }
                        if (path.tailnet && tailscale != null) Other("Open Tailscale", true) { context.startActivity(tailscale) }
                    }
                }
            }
        }
    }
}

internal const val TAILSCALE = "com.tailscale.ipn"

private fun Context.openInternetSettings() {
    try { startActivity(Intent(ACTION_INTERNET_CONNECTIVITY)) }
    catch (_: ActivityNotFoundException) { try { startActivity(Intent(ACTION_WIRELESS_SETTINGS)) } catch (_: ActivityNotFoundException) {} }
}

@Composable
private fun Main(text: String, onClick: () -> Unit) {
    val tall = ButtonDefaults.MediumContainerHeight
    Button(onClick, ButtonDefaults.shapesFor(tall), Modifier.heightIn(min = tall).widthIn(min = 200.dp), contentPadding = ButtonDefaults.contentPaddingFor(tall)) { Text(text, style = ButtonDefaults.textStyleFor(tall)) }
}

@Composable
private fun Other(text: String, enabled: Boolean, onClick: () -> Unit) =
    TextButton(onClick, ButtonDefaults.shapes(), Modifier.heightIn(min = 48.dp), enabled = enabled) { Text(text) }

/** How a stop on the way is doing: reached, where it breaks, or out of sight past the break. */
private enum class Stop { Reached, Broken, Beyond }

/** The way from the phone to the server, drawn as far as it goes. Dots run to the break during an attempt. */
@Composable
private fun Route(server: String, path: Path, trying: Boolean) {
    val stops = listOfNotNull(
        Triple(Break.Internet, R.drawable.ic_phone, "This phone"),
        if (path.tailnet) Triple(Break.Tailscale, R.drawable.ic_vpn, "Tailscale") else null,
        Triple(Break.Server, R.drawable.ic_server, server),
    )
    val at = stops.indexOfFirst { it.first == path.broken }
    val said = "The connection stops at ${stops[at].third.replaceFirstChar { it.lowercase() }.takeIf { at == 0 } ?: stops[at].third}"
    Row(Modifier.widthIn(max = 380.dp).fillMaxWidth().clearAndSetSemantics { contentDescription = said }) {
        stops.forEachIndexed { i, (_, icon, label) ->
            if (i > 0) Way(Modifier.weight(1f).height(NODE), whole = i < at, trying = trying && i == at)
            Column(Modifier.width(NODE + 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Node(icon, when { i < at -> Stop.Reached; i == at -> Stop.Broken; else -> Stop.Beyond })
                Text(label, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    color = if (i == at) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val NODE = 72.dp

@Composable
private fun Node(icon: Int, stop: Stop) {
    val c = MaterialTheme.colorScheme
    val (back, ink) = when (stop) {
        Stop.Reached -> c.primaryContainer to c.onPrimaryContainer
        Stop.Broken -> c.tertiaryContainer to c.onTertiaryContainer
        Stop.Beyond -> c.surfaceContainerHighest to c.onSurfaceVariant
    }
    Box(Modifier.size(NODE)) {
        Surface(Modifier.fillMaxSize(), if (stop == Stop.Broken) MaterialShapes.Cookie9Sided.toShape() else CircleShape, back, ink) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(32.dp)) }
        }
        // A mark as well as a colour, so neither carries it alone.
        if (stop != Stop.Beyond) Surface(
            Modifier.align(Alignment.BottomEnd).size(26.dp), CircleShape, c.surfaceContainer,
        ) {
            Surface(Modifier.padding(3.dp), CircleShape, if (stop == Stop.Broken) c.tertiary else c.primary, if (stop == Stop.Broken) c.onTertiary else c.onPrimary) {
                Box(contentAlignment = Alignment.Center) { Icon(painterResource(if (stop == Stop.Broken) R.drawable.ic_close else R.drawable.ic_check), null, Modifier.size(14.dp)) }
            }
        }
    }
}

/** The stretch between two stops: a line where it holds, dots where it doesn't. */
@Composable
private fun Way(modifier: Modifier, whole: Boolean, trying: Boolean) {
    val c = MaterialTheme.colorScheme
    // Animates only during an attempt, so a screen left open costs nothing.
    val run = if (trying) rememberInfiniteTransition("trying").animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), "dot") else null
    val quiet: Color = c.outlineVariant
    Canvas(modifier) {
        val y = size.height / 2
        val stroke = 4.dp.toPx()
        // The labels are wider than the shapes, so the line reaches into their margins.
        val from = -6.dp.toPx(); val to = size.width + 6.dp.toPx()
        if (whole) drawLine(c.primary, Offset(from, y), Offset(to, y), stroke, StrokeCap.Round)
        else {
            val dots = 4
            val lit = run?.let { (it.value * dots).toInt() }
            for (i in 0 until dots) drawCircle(if (i == lit) c.primary else quiet, stroke / 2 + 0.5.dp.toPx(), Offset(from + (to - from) * (i + 0.5f) / dots, y))
        }
    }
}
