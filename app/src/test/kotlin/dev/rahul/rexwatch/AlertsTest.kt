package dev.rahul.rexwatch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.rahul.rexwatch.ui.RexTheme
import dev.rahul.rexwatch.ui.SettingsContent
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
