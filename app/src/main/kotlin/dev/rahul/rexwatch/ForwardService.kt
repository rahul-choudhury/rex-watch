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
import dev.rahul.rexwatch.core.LocalForward
import dev.rahul.rexwatch.ui.serverName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Keeps the app running while this phone forwards ports, so the browser can reach them with Rex
 * Watch in the background. It stops itself once the last forward stops.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForwardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as App
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Forwarded ports", NotificationManager.IMPORTANCE_LOW))
        val now = app.rex.value?.forwards?.local?.value.orEmpty()
        ServiceCompat.startForeground(this, ID, ongoing(now), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (intent?.action == STOP_ALL) {
            scope.launch {
                val rex = app.rex.value ?: return@launch
                for (f in rex.forwards.local.value) try { rex.forwards.close(f.sessionId, f.id) } catch (_: IOException) { rex.forwards.stopHere(f.id) }
            }
        }
        if (!started) {
            started = true
            scope.launch {
                app.rex.filterNotNull().flatMapLatest { it.forwards.local }.collect { all ->
                    if (all.isEmpty()) stopSelf() else notifications.notify(ID, ongoing(all))
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun ongoing(all: List<LocalForward>): Notification {
        val server = app.rex.value?.connection?.baseUrl?.let(::serverName).orEmpty()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ports)
            .setContentTitle(if (all.size == 1) "Forwarding 1 port" else "Forwarding ${all.size} ports")
            .setContentText(all.joinToString(", ") { "localhost:${it.localPort}" }.ifEmpty { "From $server" })
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("place", "ports"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "Stop all", PendingIntent.getService(this, 1, Intent(this, ForwardService::class.java).setAction(STOP_ALL), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "forwards"
        private const val ID = 3
        private const val STOP_ALL = "stop_all"
        fun start(c: Context) { c.startForegroundService(Intent(c, ForwardService::class.java)) }
    }
}
