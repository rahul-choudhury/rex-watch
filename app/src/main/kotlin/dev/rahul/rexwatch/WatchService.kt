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
import dev.rahul.rexwatch.core.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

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
        ServiceCompat.startForeground(this, 1, ongoing("Connecting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!started) {
            started = true
            app.setWatching(true)
            scope.launch {
                app.rex.filterNotNull().flatMapLatest { rex -> combine(rex.link, rex.sessions) { link, all -> summary(link, all.orEmpty()) } }
                    .distinctUntilChanged().collect { notifications.notify(1, ongoing(it)) }
            }
            scope.launch { app.rex.filterNotNull().flatMapLatest { it.alerts }.collect(::alert) }
        }
        return START_STICKY
    }

    private fun summary(link: LinkState, sessions: List<Session>): String {
        if (link !is LinkState.Online) return "Reconnecting…"
        val panes = sessions.flatMap { it.panes }
        val working = panes.count { it.activity == Activity.Working }
        val blocked = panes.count { it.activity == Activity.Blocked }
        return listOfNotNull("$blocked waiting for you".takeIf { blocked > 0 }, "$working working".takeIf { working > 0 })
            .joinToString(", ").ifEmpty { "Nothing running" }
    }

    private fun ongoing(text: String): Notification = NotificationCompat.Builder(this, ONGOING)
        .setSmallIcon(R.drawable.ic_bell).setContentTitle("Watching your agents").setContentText(text)
        .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open(0, null))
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
