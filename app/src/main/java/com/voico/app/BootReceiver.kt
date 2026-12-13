package com.voico.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * AlarmManager alarms do not survive a reboot, so on BOOT_COMPLETED we
 * reschedule every future alarm kept in [AlarmStore].
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = AlarmStore(context)
        val upcoming = store.all()
        if (upcoming.isEmpty()) return
        if (!AlarmScheduler.canScheduleExactAlarms(context)) {
            Log.w(TAG, "exact alarms not permitted after boot; ${upcoming.size} alarm(s) not rescheduled")
            return
        }
        upcoming.forEach { entry ->
            try {
                AlarmScheduler.schedule(context, entry.triggerAtMillis)
                Log.i(TAG, "rescheduled alarm at ${entry.triggerAtMillis}")
            } catch (e: Exception) {
                Log.w(TAG, "failed to reschedule alarm ${entry.triggerAtMillis}", e)
            }
        }
    }

    companion object {
        private const val TAG = "VoicoBoot"
    }
}
