@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.core.Activity
import dev.rahul.rexwatch.core.Pane
import dev.rahul.rexwatch.core.ProgramStatus
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime

/** What people call the agent, from what Rex calls it. */
fun agentName(app: String?): String? = when (val a = app?.removePrefix("-")?.lowercase()) {
    null, "" -> null
    "claude", "claude-code" -> "Claude"
    "codex" -> "Codex"
    "pi" -> "pi"
    "zsh", "bash", "fish", "sh" -> "Shell"
    else -> a
}

val Pane.agent: String get() = agentName(status?.app ?: program) ?: label

/** The first line under a session's name: who, and what state it is in, in plain words. */
fun headline(pane: Pane): String {
    val who = pane.agent
    val s = pane.status
    return when (pane.activity) {
        Activity.Blocked -> when (s?.waitingFor) {
            "permission" -> "$who needs your approval"
            "auth" -> "$who needs you to sign in"
            "question" -> "$who has a question"
            else -> "$who is waiting for you"
        }
        Activity.Failed -> "$who hit an error"
        Activity.Finished -> "$who finished"
        Activity.Working -> "$who is working"
        Activity.Idle -> who
    }
}

/** The detail an agent gave, or where it is running when it gave none. */
fun detail(pane: Pane): String? {
    val s = pane.status
    val said = (s?.message ?: s?.title)?.trim()?.takeIf { it.isNotEmpty() }
    return said?.replaceFirstChar { it.uppercase() } ?: pane.cwd?.let(::shortPath)
}

fun shortPath(path: String): String = path.trimEnd('/').replace(Regex("^/home/[^/]+|^/Users/[^/]+"), "~").ifEmpty { "/" }

/** "now", "4 min", "2 h", "3 d": how long the state has held. */
fun since(status: ProgramStatus?, now: Instant): String? {
    val at = status?.updatedAt?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: return null
    val d = Duration.between(at, now).coerceAtLeast(Duration.ZERO)
    return when {
        d.toMinutes() < 1 -> "now"
        d.toHours() < 1 -> "${d.toMinutes()} min"
        d.toDays() < 1 -> "${d.toHours()} h"
        else -> "${d.toDays()} d"
    }
}

/** The leading mark for a state: shape and colour together, so neither carries it alone. */
@Composable
fun StatusMark(a: Activity, size: Dp = 40.dp) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(size), Alignment.Center) {
        when (a) {
            Activity.Working -> WorkingRing(size)
            Activity.Blocked -> Badge(MaterialShapes.Cookie9Sided, c.tertiary, c.onTertiary, R.drawable.ic_hand, size)
            Activity.Failed -> Badge(MaterialShapes.Square, c.error, c.onError, R.drawable.ic_close, size)
            Activity.Finished -> Badge(MaterialShapes.Circle, c.primaryContainer, c.onPrimaryContainer, R.drawable.ic_check, size)
            Activity.Idle -> Surface(Modifier.size(size * 0.3f), CircleShape, c.outline) {}
        }
    }
}

@Composable
private fun Badge(shape: androidx.graphics.shapes.RoundedPolygon, fill: Color, ink: Color, icon: Int, size: Dp) =
    Surface(Modifier.size(size), shape.toShape(), fill, ink) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), null, Modifier.size(size * 0.5f)) }
    }

/** A wavy ring turning for as long as the agent works. Small, it goes without the icon, and its waves shrink to stay round. */
@Composable
private fun WorkingRing(size: Dp) {
    val c = MaterialTheme.colorScheme
    val small = size < 36.dp
    CircularWavyProgressIndicator(
        Modifier.size(size), color = c.primary, trackColor = c.secondaryContainer,
        wavelength = if (small) 9.dp else WavyProgressIndicatorDefaults.CircularWavelength,
    )
    if (!small) Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(size * 0.42f), tint = c.primary)
}
