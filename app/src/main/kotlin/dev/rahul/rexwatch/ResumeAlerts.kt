package dev.rahul.rexwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** An update or a restart of the phone ends the alerts service, and Android doesn't bring it back: this does. */
class ResumeAlerts : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED || intent.action == Intent.ACTION_BOOT_COMPLETED) (context.applicationContext as App).resumeAlerts()
    }
}
