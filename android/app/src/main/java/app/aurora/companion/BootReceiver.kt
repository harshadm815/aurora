package app.aurora.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After the phone restarts: sets the reminder alarms again, and reconnects if "Stay connected" is on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // After a restart, and after the app is updated (an update can clear its alarms too).
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Alarms.reschedule(context)                     // Android forgets alarms when it restarts (the PC's and yours)
        Health.schedule(context)                       // the 15-minute step reading, if tracking is on
        LinkService.start(context)
    }
}
