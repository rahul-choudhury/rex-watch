package dev.rahul.rexwatch

import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.ScreenParser
import dev.rahul.rexwatch.ui.HomeContent
import dev.rahul.rexwatch.ui.TerminalContent
import dev.rahul.rexwatch.ui.NewTabSheet
import dev.rahul.rexwatch.ui.PortsContent
import dev.rahul.rexwatch.ui.PhoneForward
import dev.rahul.rexwatch.core.*
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.rahul.rexwatch.ui.NewSessionContent
import dev.rahul.rexwatch.ui.SettingsContent
import dev.rahul.rexwatch.ui.RexTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pixel 9-sized renders of the home screen. Record with ./gradlew :app:recordRoborazziDebug */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class HomeShots {
    @get:Rule val compose = createComposeRule()

    /** The working indicators animate forever, so time is stepped by hand rather than waited out. */
    fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dark = dark, dynamic = false, content = content) }
        compose.mainClock.advanceTimeBy(600)
        compose.onRoot().captureRoboImage("build/shots/$name.png")
    }

    @Test fun light() = shot("home-light") { HomeContent("dev-box-rex", LinkState.Online, Sample.sessions, watching = true, now = Sample.now) }
    @Test fun dark() = shot("home-dark", dark = true) { HomeContent("dev-box-rex", LinkState.Online, Sample.sessions, watching = true, now = Sample.now) }
    @Test fun offline() = shot("home-offline") { HomeContent("dev-box-rex", LinkState.Offline("timed out after 10 s"), Sample.sessions.drop(2), watching = false, now = Sample.now) }
    @Test fun empty() = shot("home-empty") { HomeContent("dev-box-rex", LinkState.Online, emptyList(), watching = false, now = Sample.now) }

    private val claude = Sample.sessions.first()
    @Test fun terminal() = shot("terminal-light") { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "") }
    @Test fun terminalDark() = shot("terminal-dark", dark = true) { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "Use the release build instead") }
    @Test fun terminalTabs() = shot("terminal-tabs") { val s = Sample.sessions[3]; TerminalContent(s, s.panes.first().id, SampleScreen.screen, LinkState.Offline("timed out"), closed = false, draft = "") }

    /** Claude scrolled back, from a full-screen program: its pinned prompt is the first row, whole. */
    @Test fun terminalScrolledBack() = shot("terminal-scrolled", dark = true) {
        TerminalContent(claude, claude.panes.first().id, ScrolledClaude.at(40), LinkState.Online, closed = false, draft = "")
    }

    /** The sheet is its own window, so the whole screen is captured rather than the root. */
    private fun sheetShot(name: String, dark: Boolean, starting: String?) {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dark = dark, dynamic = false) {
            TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "")
            NewTabSheet(claude.panes.first().cwd, starting, onDismiss = {}) {}
        } }
        compose.mainClock.advanceTimeBy(1500)
        captureScreenRoboImage("build/shots/$name.png")
    }
    @Test fun newTab() = sheetShot("new-tab-light", dark = false, starting = null)
    @Test fun newTabDark() = sheetShot("new-tab-dark", dark = true, starting = "codex")

    private val mine = listOf(PhoneForward(LocalForward("block:f1", "session:a", "127.0.0.1", 5173, 5173), "rex-android", 2))
    private val others = listOf(
        Forward("block:f2", "session:b", "api-server", true, "127.0.0.1:8080", "127.0.0.1:8080", "studio", false, 1),
        Forward("block:f3", "session:e", "infra", true, "127.0.0.1:9090", "127.0.0.1:9090", null, false, 0),
    )
    private val listening = listOf(
        OpenPort("session:b", "api-server", "block:b1", 8080, "127.0.0.1", "go"),
        OpenPort("session:d", "blog", "block:d1", 4000, "127.0.0.1", "hugo"),
    )
    @Test fun ports() = shot("ports-light") { PortsContent("dev-box-rex", LinkState.Online, mine, others, listening, busy = setOf("session:d 4000")) }
    @Test fun portsDark() = shot("ports-dark", dark = true) { PortsContent("dev-box-rex", LinkState.Online, mine, others, listening) }
    @Test fun portsEmpty() = shot("ports-empty") { PortsContent("dev-box-rex", LinkState.Online, emptyList(), emptyList(), emptyList()) }

    private val projects = listOf("/home/opc/code/personal/rex-android", "/home/opc/code/personal/blog", "/home/opc/code/work/api-server", "/home/opc/code/work/infra", "/home/opc/code/work/web")
    @Test fun newSession() = shot("new-light") { NewSessionContent("claude", "", projects, starting = null) }
    @Test fun newSessionFiltered() = shot("new-filter-dark", dark = true) { NewSessionContent("codex", "work", projects, starting = "/home/opc/code/work/api-server") }
    @Test fun settings() = shot("settings-light") { SettingsContent("https://dev-box-rex.example.ts.net", listOf("~/code/work", "~/code/personal"), first = false, version = "0.1") }
    @Test fun firstRun() = shot("first-run-dark", dark = true) { SettingsContent("", emptyList(), first = true, version = "0.1") }
}
