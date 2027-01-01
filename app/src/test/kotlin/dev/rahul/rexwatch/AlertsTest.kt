package dev.rahul.rexwatch

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.ui.Path
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.SettingsContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration

/** Alerts stay as the person left them, whatever ends the service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class AlertsTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val started get() = shadowOf(app).nextStartedService?.component?.className

    @Before fun setUp() {
        app.settings.server = "https://box.example.ts.net"
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        while (shadowOf(app).nextStartedService != null) Unit
    }

    /** What Android does: finds the receiver in the manifest and hands it the broadcast. */
    private fun broadcast(action: String) {
        val found = app.packageManager.queryBroadcastReceivers(Intent(action).setPackage(app.packageName), PackageManager.MATCH_ALL)
        assertTrue("nothing in the manifest listens for $action", found.any { it.activityInfo.name == ResumeAlerts::class.java.name })
        ResumeAlerts().onReceive(app, Intent(action))
    }

    @Test fun anUpdateOrARestartBringsAlertsBack() {
        app.setAlerts(true)
        assertEquals(WatchService::class.java.name, started)
        for (action in listOf(Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_BOOT_COMPLETED)) {
            broadcast(action)
            assertEquals(action, WatchService::class.java.name, started)
        }
    }

    @Test fun theServiceEndingByItselfIsNotTurningAlertsOff() {
        app.setAlerts(true)
        val service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        assertTrue(app.watching.value)
        service.destroy()
        assertFalse(app.watching.value)
        assertTrue(Settings(app).alerts)
    }

    /** The ongoing notification gives the app's own reasons, and doesn't claim to watch when it can't. */
    @Test fun theNotificationSaysWhyNothingIsWatched() {
        val link = MutableStateFlow<LinkState>(LinkState.Online); val path = MutableStateFlow(Path())
        val said = ArrayList<Watching>()
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        scope.launch { watching(link, MutableStateFlow(Sample.sessions), path, "box").collect { said += it } }
        fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        try {
            pass(0); assertEquals("Watching your agents", said.single().title)
            // A short drop says nothing.
            link.value = LinkState.Offline("timed out"); pass(1_000); link.value = LinkState.Connecting; pass(1_000); link.value = LinkState.Online; pass(5_000)
            assertEquals(1, said.size)
            link.value = LinkState.Offline("timed out"); pass(3_000)
            assertEquals("Can't reach your agents" to "box isn't answering. Alerts resume once it does.", said.last().run { title to text })
            // Its own retries don't flicker.
            repeat(3) { link.value = LinkState.Connecting; pass(4_000); link.value = LinkState.Offline("timed out"); pass(4_000) }
            assertEquals(2, said.size)
            path.value = Path(Network(internet = true, vpn = false)); pass(0)
            assertTrue(said.last().text.startsWith("Tailscale is off") && said.last().tailscale)
            path.value = Path(Network(internet = false, vpn = false)); pass(0)
            assertTrue(said.last().text.startsWith("You're offline") && !said.last().tailscale)
            path.value = Path(); link.value = LinkState.Online; pass(0)
            assertEquals(said.first(), said.last())
        } finally { scope.cancel() }
    }

    @Test fun tailscaleOffCanBeMendedFromTheNotification() {
        val main = ComponentName("com.tailscale.ipn", "com.tailscale.ipn.MainActivity")
        shadowOf(app.packageManager).addActivityIfNotPresent(main)
        shadowOf(app.packageManager).addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        // Wi-Fi, and no VPN over it.
        val networks = app.getSystemService(ConnectivityManager::class.java)
        val wifi = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }
        shadowOf(networks).networkCallbacks.forEach { it.onCapabilitiesChanged(networks.activeNetwork!!, wifi) }
        app.connectTo("https://box.example.ts.net")
        val service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(1)
        assertEquals("Can't reach your agents", shown.extras.getString("android.title"))
        assertEquals(listOf("Open Tailscale", "Stop"), shown.actions.map { it.title.toString() })
        assertEquals(main, shadowOf(shown.actions[0].actionIntent).savedIntent.component)
        service.destroy(); app.connectTo("")
    }

    @Test fun turnedOffStaysOff() {
        app.setAlerts(true); app.setAlerts(false)
        while (shadowOf(app).nextStartedService != null) Unit
        broadcast(Intent.ACTION_MY_PACKAGE_REPLACED)
        assertNull(started)
    }

    @Test fun stopOnTheNotificationTurnsThemOff() {
        app.setAlerts(true)
        Robolectric.buildService(WatchService::class.java, Intent(app, WatchService::class.java).setAction("stop")).create().startCommand(0, 1)
        assertFalse(Settings(app).alerts)
    }

    @Test fun withoutNotificationsAllowedNothingStarts() {
        app.settings.alerts = true
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        broadcast(Intent.ACTION_BOOT_COMPLETED)
        assertNull(started)
    }

    @Test fun theSwitchIsInSettings() {
        var asked: Boolean? = null
        compose.setContent { RexTheme(dark = false, dynamic = false) { SettingsContent("https://box.example.ts.net", emptyList(), first = false, version = "1", watching = false, onWatch = { asked = it }) } }
        compose.onNodeWithText("When an agent needs you").performClick()
        assertEquals(true, asked)
    }
}
