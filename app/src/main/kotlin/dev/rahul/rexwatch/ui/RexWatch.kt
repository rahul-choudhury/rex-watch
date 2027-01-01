@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rahul.rexwatch.App
import kotlinx.coroutines.CancellationException

/** Where the person is, as a string so it survives the process: home, new, settings, ports, share, a pane, or a pane's changes. */
private fun depth(place: String) = when { place == "home" -> 0; place.startsWith("changes ") -> 2; else -> 1 }

/** Where back leads. */
private fun above(place: String) = if (place.startsWith("changes ")) "pane " + place.removePrefix("changes ") else "home"

/** Panes of one session are one place: switching tabs animates inside the terminal screen, not the whole of it. */
private fun placeKey(place: String) = if (place.startsWith("pane ")) place.substringBeforeLast(' ') else place

@Composable
fun RexWatch(app: App) {
    RexTheme {
        val rex by app.rex.collectAsStateWithLifecycle()
        var place by rememberSaveable { mutableStateOf("home") }
        val asked by app.goTo.collectAsStateWithLifecycle()
        LaunchedEffect(asked) { asked?.let { place = it; app.goTo.value = null } }

        var pull by remember { mutableFloatStateOf(0f) }
        PredictiveBackHandler(enabled = place != "home" && rex != null) { progress ->
            try { progress.collect { pull = it.progress }; place = above(place); app.shared.value = null } catch (_: CancellationException) {} finally { pull = 0f }
        }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val live = rex
            if (live == null) { SettingsScreen(app, first = true) { place = "home" }; return@Surface }
            val slide = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
            val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            // A terminal keeps its unsent message while its changes are read, and lets go of it once left for elsewhere.
            val kept = rememberSaveableStateHolder()
            var lastPane by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(place) {
                val now = when { place.startsWith("pane ") -> placeKey(place); place.startsWith("changes ") -> placeKey(above(place)); else -> null }
                lastPane?.let { if (it != now) kept.removeState(it) }
                lastPane = now
            }
            AnimatedContent(place, label = "place", contentKey = ::placeKey, transitionSpec = {
                val way = if (depth(targetState) >= depth(initialState)) 1 else -1
                (slideInHorizontally(slide) { way * it / 5 } + fadeIn(fade)) togetherWith (slideOutHorizontally(slide) { -way * it / 5 } + fadeOut(fade))
            }) { at ->
                Box(Modifier.fillMaxSize().graphicsLayer {
                    if (at == place) { val k = 1f - pull * 0.08f; scaleX = k; scaleY = k; alpha = 1f - pull * 0.3f }
                }) {
                    val go = { to: String -> place = to }
                    when {
                        at == "new" -> NewSessionScreen(app, live, onBack = { go("home") }) { go("pane ${it.sessionId} ${it.id}") }
                        at == "settings" -> SettingsScreen(app, first = false) { go("home") }
                        at == "ports" -> PortsScreen(app, live) { go("home") }
                        at == "share" -> ShareScreen(app, live, onBack = { app.shared.value = null; go("home") }) { go("pane ${it.sessionId} ${it.id}") }
                        at.startsWith("pane ") -> {
                            val (_, session, pane) = at.split(' ')
                            kept.SaveableStateProvider(placeKey(at)) {
                                TerminalScreen(live, session, pane, app = app, onBack = { go("home") }, onChanges = { go("changes $session $pane") }, onPane = { go("pane $session $it") })
                            }
                        }
                        at.startsWith("changes ") -> {
                            val (_, session, pane) = at.split(' ')
                            ChangesScreen(app, live, session, pane) { go(above(at)) }
                        }
                        else -> HomeScreen(app, live, onNew = { go("new") }, onSettings = { go("settings") }, onPorts = { go("ports") }) { go("pane ${it.sessionId} ${it.id}") }
                    }
                }
            }
        }
    }
}
