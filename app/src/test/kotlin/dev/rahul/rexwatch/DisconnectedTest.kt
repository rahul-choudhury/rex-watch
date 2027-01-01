package dev.rahul.rexwatch

import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.ui.Break
import dev.rahul.rexwatch.ui.HomeContent
import dev.rahul.rexwatch.ui.Path
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.onTailnet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** Out of reach, Home says so and why, rather than leaving old sessions up as if they were live. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class DisconnectedTest {
    @get:Rule val compose = createComposeRule()
    private var link by mutableStateOf<LinkState>(LinkState.Online)
    private var path by mutableStateOf(Path())
    private var retries = 0
    private val off = LinkState.Offline("timed out")

    private fun home() {
        compose.mainClock.autoAdvance = false
        compose.setContent { RexTheme(dark = false, dynamic = false) { HomeContent("box", link, Sample.sessions, now = Sample.now, path = path, onRetry = { retries++ }) } }
        pass(600)
    }
    private fun pass(ms: Long) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle(); compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
    private fun shows(text: String) = compose.onNodeWithText(text).assertIsDisplayed()
    private fun hides(text: String) = compose.onNodeWithText(text).assertDoesNotExist()

    @Test fun aShortDropDoesNotDisturbTheList() {
        home()
        link = off; pass(1_000); link = LinkState.Connecting; pass(500)
        shows("dotfiles")
        link = LinkState.Online; pass(5_000)
        shows("dotfiles")
    }

    @Test fun aLongerDropReplacesTheListUntilItIsBack() {
        home()
        link = off; pass(4_000)
        shows("box isn't answering"); hides("dotfiles")
        // The app keeps trying by itself, which must not flicker.
        link = LinkState.Connecting; pass(5_000)
        shows("box isn't answering")
        link = LinkState.Online; pass(1_000)
        shows("dotfiles"); hides("box isn't answering")
    }

    @Test fun aSlowConnectionIsNotCalledAFailure() {
        home()
        link = LinkState.Connecting; pass(6_000)
        hides("box isn't answering"); hides("dotfiles")
        shows("Connecting to box…")
    }

    @Test fun tailscaleOffIsSaidAtOnce() {
        home()
        link = LinkState.Connecting; path = Path(Network(internet = true, vpn = false)); pass(600)
        shows("Tailscale is off"); hides("dotfiles")
        path = Path(Network(internet = false, vpn = false)); pass(600)
        shows("You're offline")
    }

    @Test fun tryAgainTriesAndSaysSo() {
        home()
        link = off; pass(4_000)
        compose.onNodeWithText("Try again").performClick(); pass(300)
        assertEquals(1, retries)
        shows("Trying…")
        pass(2_000)
        shows("Try again")
    }

    @Test fun whatThePhoneIsOn() {
        fun on(vararg ways: Int) = Network.of(ShadowNetworkCapabilities.newInstance().also { c -> ways.forEach { shadowOf(c).addTransportType(it) } })
        val wifi = NetworkCapabilities.TRANSPORT_WIFI; val vpn = NetworkCapabilities.TRANSPORT_VPN
        assertEquals(Network(internet = true, vpn = true), on(wifi, vpn))
        assertEquals(Network(internet = true, vpn = false), on(wifi))
        assertEquals("a VPN with nothing under it", Network(internet = false, vpn = true), on(vpn))
        assertEquals(Network(internet = false, vpn = false), Network.of(null))
    }

    @Test fun onlyATailnetServerNeedsTailscale() {
        for (u in listOf("https://box.example.ts.net", "https://box.example.ts.net:8443/", "https://100.100.1.2")) assertTrue(u, onTailnet(u))
        for (u in listOf("https://rex.example.com", "https://100.1.2.3", "http://127.0.0.1:7391")) assertFalse(u, onTailnet(u))
        assertEquals(Break.Server, Path(Network(internet = true, vpn = false), tailnet = false).broken)
    }
}
