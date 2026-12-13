package com.voico.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Fired by the [android.app.AlarmManager.setAlarmClock] PendingIntent.
 * Primary path: open the ringing screen (it shows over the lock screen).
 * Fallback: a high-priority notification that opens the same screen, in case
 * the background activity start is blocked.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Alarm"
        Log.i(TAG, "alarm fired: $label")
        // This alarm is done — drop it from the manage list.
        intent?.getLongExtra(EXTRA_TRIGGER_AT, -1L)?.takeIf { it > 0 }?.let { trigger ->
            try {
                AlarmStore(context).remove(trigger)
            } catch (_: Exception) {
            }
        }

        val ringIntent = Intent(context, AlarmRingActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_LABEL, label)
        }
        try {
            context.startActivity(ringIntent)
        } catch (e: Exception) {
            Log.w(TAG, "direct start of ringing activity failed, notification fallback used", e)
        }
        postFallbackNotification(context, label, ringIntent)
    }

    private fun postFallbackNotification(context: Context, label: String, ringIntent: Intent) {
        try {
            val manager = NotificationManagerCompat.from(context)
            val channelId = "voico_alarms"
            val channel = NotificationChannel(
                channelId, "Voico alarms", NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)

            val pi = PendingIntent.getActivity(
                context, 7, ringIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(label)
                .setContentText("Tap to stop")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            manager.notify(42, notification)
        } catch (e: Exception) {
            Log.w(TAG, "fallback notification failed", e)
        }
    }

    companion object {
        private const val TAG = "VoicoAlarm"
        const val EXTRA_LABEL = "alarm_label"
        const val EXTRA_TRIGGER_AT = "trigger_at"
    }
}
