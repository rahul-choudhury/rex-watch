package dev.rahul.rexwatch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.rahul.rexwatch.core.Activity
import dev.rahul.rexwatch.core.Alert
import dev.rahul.rexwatch.core.LinkState
import dev.rahul.rexwatch.core.RexConnection
import dev.rahul.rexwatch.core.Session
import dev.rahul.rexwatch.ui.Break
import dev.rahul.rexwatch.ui.GRACE_MS
import dev.rahul.rexwatch.ui.Path
import dev.rahul.rexwatch.ui.TAILSCALE
import dev.rahul.rexwatch.ui.onTailnet
import dev.rahul.rexwatch.ui.serverName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** What the ongoing notification says. [tailscale] when turning that on is the way to mend it. */
data class Watching(val title: String, val text: String, val tailscale: Boolean = false)

private const val WATCHING = "Watching your agents"

/**
 * What to say as the connection comes and goes: the same reasons as the app's own screens give. A
 * drop gets [GRACE_MS] to mend, unless the phone can see there is no way through, and the app's own
 * retries don't change the words.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun watching(link: Flow<LinkState>, sessions: Flow<List<Session>?>, path: Flow<Path>, server: String): Flow<Watching> {
    // The last failure stays known through the attempts after it, until one works.
    val lasting = link.runningFold(LinkState.Connecting as LinkState) { last, now -> if (now is LinkState.Connecting && last is LinkState.Offline) last else now }
    return combine(lasting, sessions, path) { at, all, way ->
        when {
            at is LinkState.Online -> Watching(WATCHING, summary(all.orEmpty())) to 0L
            way.broken == Break.Internet -> lost("You're offline. Alerts resume once your phone has internet.") to 0L
            way.broken == Break.Tailscale -> lost("Tailscale is off. Alerts resume once it's on.").copy(tailscale = true) to 0L
            at is LinkState.Connecting -> Watching(WATCHING, "Connecting…") to GRACE_MS
            (at as LinkState.Offline).reason == RexConnection.REFUSED -> lost("$server refused this phone.") to GRACE_MS
            else -> lost("$server isn't answering. Alerts resume once it does.") to GRACE_MS
        }
    }.distinctUntilChanged().transformLatest { (say, wait) -> delay(wait); emit(say) }.distinctUntilChanged()
}

private fun lost(why: String) = Watching("Can't reach your agents", why)

private fun summary(sessions: List<Session>): String {
    val panes = sessions.flatMap { it.panes }
    val working = panes.count { it.activity == Activity.Working }
    val blocked = panes.count { it.activity == Activity.Blocked }
    return listOfNotNull("$blocked waiting for you".takeIf { blocked > 0 }, "$working working".takeIf { working > 0 })
        .joinToString(", ").ifEmpty { "Nothing running" }
}

/** Keeps the connection open with the screen off, and says when an agent wants its person. */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as App
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { app.settings.alerts = false; stopSelf(); return START_NOT_STICKY }
        notifications.createNotificationChannel(NotificationChannel(ONGOING, "Watching", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(ALERTS, "Agents that need you", NotificationManager.IMPORTANCE_HIGH))
        ServiceCompat.startForeground(this, 1, ongoing(Watching(WATCHING, "Connecting…")), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!started) {
            started = true
            app.setWatching(true)
            scope.launch {
                app.rex.filterNotNull().flatMapLatest { rex ->
                    val url = rex.connection.baseUrl
                    watching(rex.link, rex.sessions, app.network.map { Path(it, onTailnet(url)) }, serverName(url))
                }.collect { notifications.notify(1, ongoing(it)) }
            }
            scope.launch { app.rex.filterNotNull().flatMapLatest { it.alerts }.collect(::alert) }
        }
        return START_STICKY
    }

    private fun ongoing(say: Watching): Notification = NotificationCompat.Builder(this, ONGOING)
        .setSmallIcon(R.drawable.ic_bell).setContentTitle(say.title).setContentText(say.text).setStyle(NotificationCompat.BigTextStyle().bigText(say.text))
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open(0, null))
        .apply {
            if (say.tailscale) packageManager.getLaunchIntentForPackage(TAILSCALE)?.let {
                addAction(0, "Open Tailscale", PendingIntent.getActivity(this@WatchService, 2, it, PendingIntent.FLAG_IMMUTABLE))
            }
        }
        .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, WatchService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun alert(a: Alert) {
        val who = a.status.app?.replaceFirstChar { it.uppercase() } ?: "A program"
        val what = when (a.status.activity) {
            Activity.Blocked -> when (a.status.waitingFor) {
                "permission" -> "needs your approval"
                "auth" -> "needs you to sign in"
                else -> "is waiting for you"
            }
            Activity.Failed -> "hit an error"
            else -> "is finished"
        }
        val title = "$who $what"
        val public = NotificationCompat.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_bell).setContentTitle(title).build()
        val detail = listOfNotNull(a.sessionLabel, a.status.message ?: a.status.title).joinToString(" · ")
        notifications.notify(a.paneId, 2, NotificationCompat.Builder(this, ALERTS)
            .setSmallIcon(R.drawable.ic_bell).setContentTitle(title).setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setCategory(NotificationCompat.CATEGORY_STATUS).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .setContentIntent(open(a.paneId.hashCode(), a)).build())
    }

    private fun open(code: Int, a: Alert?) = PendingIntent.getActivity(
        this, code,
        Intent(this, MainActivity::class.java).apply { a?.let { putExtra("session", it.sessionId); putExtra("pane", it.paneId) } },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun onDestroy() { scope.cancel(); app.setWatching(false); super.onDestroy() }

    companion object {
        private const val ONGOING = "ongoing"
        private const val ALERTS = "alerts"
        private const val STOP = "stop"
        fun start(c: Context) { c.startForegroundService(Intent(c, WatchService::class.java)) }
        fun stop(c: Context) { c.stopService(Intent(c, WatchService::class.java)) }
    }
}
