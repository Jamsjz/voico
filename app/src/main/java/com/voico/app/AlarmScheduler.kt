package com.voico.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Single place that creates/cancels the [AlarmManager.setAlarmClock] alarms
 * backing Voico's alarms, so the overlay (set), the manage list (cancel) and
 * the boot receiver (reschedule) always use identical PendingIntent identity:
 * requestCode = trigger epoch-seconds, explicit AlarmReceiver component.
 * Throws SecurityException when exact alarms are not permitted.
 */
object AlarmScheduler {

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    fun schedule(context: Context, triggerAtMillis: Long) {
        val ctx = context.applicationContext
        val alarmManager = ctx.getSystemService(AlarmManager::class.java)
            ?: throw IllegalStateException("no AlarmManager")

        val now = java.util.Calendar.getInstance()
        val fireIntent = Intent(ctx, AlarmReceiver::class.java).apply {
            putExtra(
                AlarmReceiver.EXTRA_LABEL,
                "Alarm · ${AlarmTimeParser.describe(triggerAtMillis, now)}"
            )
            putExtra(AlarmReceiver.EXTRA_TRIGGER_AT, triggerAtMillis)
        }
        val operation = PendingIntent.getBroadcast(
            ctx,
            triggerAtMillis.toInt(),
            fireIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val showIntent = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.setAlarmClock(
            AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
            operation
        )
    }

    fun cancel(context: Context, triggerAtMillis: Long) {
        val ctx = context.applicationContext
        val alarmManager = ctx.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(ctx, AlarmReceiver::class.java)
        val operation = PendingIntent.getBroadcast(
            ctx,
            triggerAtMillis.toInt(),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        try {
            alarmManager.cancel(operation)
        } finally {
            operation.cancel()
        }
    }
}
