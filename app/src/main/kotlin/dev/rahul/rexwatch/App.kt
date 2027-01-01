package dev.rahul.rexwatch

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rahul.rexwatch.core.Rex
import dev.rahul.rexwatch.core.RexConnection
import dev.rahul.rexwatch.core.Seen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var server: String
        get() = prefs.getString("server", "").orEmpty()
        set(v) = prefs.edit().putString("server", v).apply()
    var roots: List<String>
        get() = prefs.getString("roots", "~/code/work\n~/code/personal").orEmpty().lines().filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("roots", v.joinToString("\n")).apply()
    var agent: String
        get() = prefs.getString("agent", "claude").orEmpty()
        set(v) = prefs.edit().putString("agent", v).apply()
    /** Whether long lines of a diff wrap, rather than scroll sideways. */
    var wrapDiff: Boolean
        get() = prefs.getBoolean("wrapDiff", false)
        set(v) = prefs.edit().putBoolean("wrapDiff", v).apply()
    /** The results already looked at, so that they stay so after the app restarts. */
    var seen: Set<String>
        get() = prefs.getStringSet("seen", null).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet("seen", v).apply()
    /** Whether the person wants alerts. The service can end without them: an update or a restart ends it. */
    var alerts: Boolean
        get() = prefs.getBoolean("alerts", false)
        set(v) = prefs.edit().putBoolean("alerts", v).apply()

    companion object {
        /** `dev-box-rex.example.ts.net` is enough; plain HTTP has to be asked for. */
        fun normalise(raw: String): String = raw.trim().trimEnd('/').let { if (it.isEmpty() || "://" in it) it else "https://$it" }
    }
}

/** What the phone is on. [vpn] is any VPN: Android doesn't say whose. */
data class Network(val internet: Boolean, val vpn: Boolean) {
    companion object {
        private val WAYS = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_BLUETOOTH, NetworkCapabilities.TRANSPORT_USB)
        /** A VPN stays up with nothing under it, such as in flight mode, and lists what it runs over when there is. */
        fun of(c: NetworkCapabilities?) = Network(c != null && WAYS.any(c::hasTransport), c?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
    }
}

/** Owns the one connection. It is open while the app is on screen, or while Watch is on. */
class App : Application() {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings private set

    private val _rex = MutableStateFlow<Rex?>(null)
    val rex: StateFlow<Rex?> = _rex
    /** True while the alerts service runs. What the person asked for is [Settings.alerts]. */
    val watching = MutableStateFlow(false)
    private val _network = MutableStateFlow(Network(internet = true, vpn = true))
    /** What the phone is on, to say why the server can't be reached. */
    val network: StateFlow<Network> = _network
    /** The place a tapped notification asks for, such as a pane or the ports. */
    val goTo = MutableStateFlow<String?>(null)
    /** What another app shared, until the person picks an agent for it. */
    val shared = MutableStateFlow<Shared?>(null)
    /** Shared text on its way to a pane's message field, by pane. */
    val drafts = MutableStateFlow<Map<String, String>>(emptyMap())
    val uploads by lazy { Uploads(this, main) { _rex.value } }
    /** True while files are on their way: the connection stays up for them. */
    private var uploading = false
    /** True while this phone forwards a port: the connection and the app stay up for it. */
    private var forwarding = false
    private var forwardsJob: Job? = null

    private var rexScope: CoroutineScope? = null
    private var visible = false
    private var closing: Job? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        main.launch { uploads.all.collect { all -> val on = all.any { it.problem == null && !it.held }; if (on != uploading) { uploading = on; update() } } }
        connectTo(settings.server)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { visible = true; update(); _rex.value?.connection?.check(); resumeAlerts() }
            override fun onStop(owner: LifecycleOwner) { visible = false; update() }
        })
        val networks = getSystemService(ConnectivityManager::class.java)
        _network.value = Network.of(networks.getNetworkCapabilities(networks.activeNetwork))
        networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { networkChanged() }
            override fun onCapabilitiesChanged(network: android.net.Network, to: NetworkCapabilities) {
                val now = Network.of(to)
                if (_network.value != now) { _network.value = now; networkChanged() }
            }
            override fun onLost(network: android.net.Network) { _network.value = Network.of(null); networkChanged() }
        })
    }

    private fun networkChanged() { _rex.value?.connection?.run { retryNow(); check() } }

    fun connectTo(server: String) {
        settings.server = server
        uploads.cancelAll()
        forwardsJob?.cancel(); forwarding = false
        rexScope?.let { _rex.value?.forwards?.stopAllHere(); _rex.value?.stop(); it.cancel() }
        _rex.value = null
        if (server.isBlank()) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { rexScope = it }
        // Other devices list this phone by its model, as in "Pixel 9", rather than by an ID.
        val rex = Rex(RexConnection(server, scope, label = android.os.Build.MODEL), scope, Seen(settings.seen) { settings.seen = it })
        _rex.value = rex
        forwardsJob = main.launch {
            rex.forwards.local.collect { all ->
                val on = all.isNotEmpty()
                if (on && !forwarding) ForwardService.start(this@App)
                if (on != forwarding) { forwarding = on; update() }
            }
        }
        update()
    }

    /** The person turning alerts on or off: remembered, so that only they can change it. */
    fun setAlerts(on: Boolean) {
        settings.alerts = on
        if (on) WatchService.start(this) else WatchService.stop(this)
    }

    /** Starts the alerts service again if the person wants it and something else ended it. */
    fun resumeAlerts() {
        if (!settings.alerts || watching.value || settings.server.isBlank()) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // Android can refuse a start from the background; opening the app tries again.
        try { WatchService.start(this) } catch (_: IllegalStateException) {}
    }

    fun setWatching(on: Boolean) { watching.value = on; update() }

    private fun update() {
        closing?.cancel()
        val rex = _rex.value ?: return
        if (visible || watching.value || forwarding || uploading) { rex.start(); rex.connection.retryNow() }
        // A glance at another app should not cost a reconnect.
        else closing = main.launch { delay(30_000); rex.stop() }
    }
}
