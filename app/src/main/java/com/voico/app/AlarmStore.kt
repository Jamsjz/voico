package com.voico.app

import android.content.Context
import android.content.SharedPreferences

/** One scheduled alarm as shown in the manage list. [triggerAtMillis] is its id. */
data class AlarmEntry(val triggerAtMillis: Long)

/**
 * Persistent list of forthcoming alarms in the same SharedPreferences file as
 * [ContactMemory] (keys `alarm:<triggerAtMillis>`). The AlarmManager itself
 * holds the actual scheduled PendingIntent; this store exists so the user can
 * see/cancel alarms in the UI and so they can be rescheduled after a reboot.
 */
class AlarmStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(triggerAtMillis: Long) {
        prefs.edit().putString(PREFIX + triggerAtMillis, "").apply()
    }

    fun remove(triggerAtMillis: Long) {
        prefs.edit().remove(PREFIX + triggerAtMillis).apply()
    }

    fun clear() {
        val keys = prefs.all.keys.filter { it.startsWith(PREFIX) }
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        editor.apply()
    }

    /**
     * All future alarms, soonest first. Entries in the past (other than one
     * firing right now, within a 60 s grace window) are pruned from storage.
     */
    fun all(nowMillis: Long = System.currentTimeMillis()): List<AlarmEntry> {
        val entries = prefs.all.keys
            .filter { it.startsWith(PREFIX) }
            .mapNotNull { it.removePrefix(PREFIX).toLongOrNull() }
            .sorted()
        val editor = prefs.edit()
        var changed = false
        val future = entries.filter { trigger ->
            if (trigger < nowMillis - 60_000) {
                editor.remove(PREFIX + trigger); changed = true; false
            } else true
        }
        if (changed) editor.apply()
        return future.map { AlarmEntry(it) }
    }

    companion object {
        private const val PREFS_NAME = "voico"
        private const val PREFIX = "alarm:"
    }
}
