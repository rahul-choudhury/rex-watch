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
import dev.rahul.rexwatch.ui.Path
import dev.rahul.rexwatch.ui.TerminalContent
import dev.rahul.rexwatch.ui.NewTabSheet
import dev.rahul.rexwatch.ui.PortsContent
import dev.rahul.rexwatch.ui.PhoneForward
import dev.rahul.rexwatch.core.*
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.rahul.rexwatch.ui.NewSessionContent
import dev.rahul.rexwatch.ui.SettingsContent
import dev.rahul.rexwatch.ui.RexTheme
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.rahul.rexwatch.ui.ShareContent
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

    @Test fun light() = shot("home-light") { HomeContent("dev-box-rex", LinkState.Online, Sample.sessions, now = Sample.now) }
    @Test fun dark() = shot("home-dark", dark = true) { HomeContent("dev-box-rex", LinkState.Online, Sample.sessions, now = Sample.now) }
    private fun away(name: String, dark: Boolean = false, internet: Boolean = true, vpn: Boolean = true) {
        // Installed, so that the button to open it shows.
        val pm = org.robolectric.Shadows.shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<App>().packageManager)
        val main = android.content.ComponentName("com.tailscale.ipn", "com.tailscale.ipn.MainActivity")
        pm.addActivityIfNotPresent(main)
        pm.addIntentFilterForActivity(main, android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) })
        shot(name, dark) { HomeContent("dev-box-rex", LinkState.Offline("timed out after 10 s"), Sample.sessions, now = Sample.now, path = Path(Network(internet, vpn))) }
    }
    @Test fun noTailscale() = away("away-tailscale-light", vpn = false)
    @Test fun noTailscaleDark() = away("away-tailscale-dark", dark = true, vpn = false)
    @Test fun noInternet() = away("away-internet-light", internet = false, vpn = false)
    @Test fun noAnswer() = away("away-server-light")
    @Test fun noAnswerDark() = away("away-server-dark", dark = true)
    @Test @Config(qualifiers = "w640dp-h320dp-xxhdpi") fun noTailscaleSideways() = away("away-sideways", vpn = false)
    @Test @Config(fontScale = 1.6f) fun noTailscaleLargeText() = away("away-large-text", vpn = false)
    @Test fun portsAway() = shot("away-ports-dark", dark = true) { PortsContent("dev-box-rex", LinkState.Offline("timed out"), mine, others, listening, path = Path(Network(internet = true, vpn = false))) }
    @Test fun empty() = shot("home-empty") { HomeContent("dev-box-rex", LinkState.Online, emptyList(), now = Sample.now) }

    private val claude = Sample.sessions.first()
    @Test fun terminal() = shot("terminal-light") { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "") }
    @Test fun terminalDark() = shot("terminal-dark", dark = true) { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "Use the release build instead") }
    @Test fun terminalTabs() = shot("terminal-tabs") { val s = Sample.sessions[3]; TerminalContent(s, s.panes.first().id, SampleScreen.screen, LinkState.Offline("timed out"), closed = false, draft = "") }

    private val photo = Sending(1, "session:a", claude.panes.first().id, 1, "PXL_20261230_140512345.jpg", sent = 1_900_000, total = 4_200_000)
    private val failed = Sending(2, "session:a", claude.panes.first().id, 3, "build.log", total = 9_000, problem = "Can't reach the server. Check that Tailscale is on.")
    @Test fun uploading() = shot("upload-light") { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "Why is this cut off?", sending = listOf(photo)) }
    @Test fun uploadingDark() = shot("upload-dark", dark = true) { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "", sending = listOf(photo.copy(sent = 0, total = null, name = null), failed)) }
    private val asking = Sample.codexAsking
    @Test fun codexAsking() = shot("codex-asking-light") { TerminalContent(asking, asking.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "Maybe later") }
    @Test fun codexAskingDark() = shot("codex-asking-dark", dark = true) { TerminalContent(asking, asking.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "", sending = listOf(photo.copy(held = true, sent = 0))) }
    @Test fun share() = shot("share-light") { ShareContent(Shared(List(2) { android.net.Uri.EMPTY }, null), Sample.sessions, LinkState.Online, "dev-box-rex") }
    @Test fun shareOfflineDark() = shot("share-offline-dark", dark = true) { ShareContent(Shared(emptyList(), "https://example.com"), Sample.sessions.take(3), LinkState.Offline("timed out"), "dev-box-rex") }
    @Test fun attachSheet() = attachShot("attach-light", dark = false)
    @Test fun attachSheetDark() = attachShot("attach-dark", dark = true)
    private fun attachShot(name: String, dark: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dark = dark, dynamic = false) { TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "") } }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithContentDescription("Attach").performClick()
        // The sheet is its own window, which needs a frame to appear before its opening can run.
        repeat(5) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("build/shots/$name.png")
    }

    /** A menu is its own window too, and needs a frame to appear before its opening can run. */
    private fun menuShot(name: String, dark: Boolean, open: () -> Unit, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dark = dark, dynamic = false, content = content) }
        compose.mainClock.advanceTimeBy(600)
        open()
        repeat(5) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("build/shots/$name.png")
    }
    private fun terminalMenu(name: String, dark: Boolean) = menuShot(name, dark, { compose.onNodeWithContentDescription("More options").performClick() }) {
        val s = Sample.sessions[3]; TerminalContent(s, s.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "")
    }
    @Test fun terminalMenu() = terminalMenu("menu-light", dark = false)
    @Test fun terminalMenuDark() = terminalMenu("menu-dark", dark = true)
    @Test fun sessionMenu() = menuShot("menu-session", dark = false, { compose.onNodeWithText("dotfiles").performTouchInput { longClick() } }) {
        HomeContent("dev-box-rex", LinkState.Online, Sample.sessions, now = Sample.now)
    }
    /** Keys squash towards a square while a finger is on them. */
    @Test fun pressedKey() = menuShot("key-pressed", dark = false, { compose.onNodeWithText("Ctrl C").performTouchInput { down(center) } }) {
        TerminalContent(claude, claude.panes.first().id, SampleScreen.screen, LinkState.Online, closed = false, draft = "")
    }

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
    @Test fun settingsDark() = shot("settings-dark", dark = true) { SettingsContent("https://dev-box-rex.example.ts.net", listOf("~/code/work", "~/code/personal"), first = false, version = "0.1", watching = true) }
    @Test fun firstRun() = shot("first-run-dark", dark = true) { SettingsContent("", emptyList(), first = true, version = "0.1") }
}
