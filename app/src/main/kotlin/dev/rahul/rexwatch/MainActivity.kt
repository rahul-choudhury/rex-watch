package dev.rahul.rexwatch

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.rahul.rexwatch.ui.RexWatch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        setContent { RexWatch(application as App) }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }

    private fun take(intent: Intent) {
        val app = application as App
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            // Reopening the app from Recents hands over the same share again: it was dealt with then.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) Shared.from(intent, packageName)?.let { app.shared.value = it; app.goTo.value = "share" }
            return
        }
        // Only the ports screen: other apps can send this activity extras too.
        if (intent.getStringExtra("place") == "ports") { app.goTo.value = "ports"; return }
        val session = intent.getStringExtra("session") ?: return
        app.goTo.value = "pane $session ${intent.getStringExtra("pane") ?: return}"
    }
}
