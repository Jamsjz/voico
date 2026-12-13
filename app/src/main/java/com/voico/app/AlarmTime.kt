package com.voico.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Parsing spoken alarm times and resolving them to the *next* occurrence.
 *
 * Rules (per spec):
 *  - No am/pm, hour ≤ 12 ("8:30"): whichever is sooner — today's morning
 *    (08:30) or evening (20:30) occurrence; tomorrow's morning if both passed.
 *    So at 01:00 "8:30" is this morning, but at 13:00 it is this evening.
 *  - Explicit am/pm ("8:30 pm", "12:25 am"): that meridiem, today if still
 *    ahead, otherwise tomorrow.
 *  - 24-hour input ("17:30", "12:25" read as-is, "0530"): used verbatim,
 *    today if ahead, otherwise tomorrow.
 *
 * Accepted forms include digits ("5:30", "5 30", "17:30", "7 am") and words
 * ("five thirty", "eight oh five", "seven o'clock", "seventeen thirty pm").
 * A trailing "in the morning/evening…" hint counts as am/pm.
 */
object AlarmTimeParser {

    /** [spokenHour] is exactly what the user said (0–23, or 1–12 with am/pm). */
    data class Parsed(
        val spokenHour: Int,
        val minute: Int,
        /** true = am, false = pm, null = unspecified. */
        val ampmIsAm: Boolean?
    )

    // ------------------------------------------------------------ detection

    fun isAlarmCommand(normalizedUtterance: String): Boolean {
        val t = normalizedUtterance.split(" ").filter { it.isNotEmpty() }
        return "alarm" in t ||
            (t.firstOrNull() == "wake" && "me" in t) ||
            ("wake" in t && "me" in t && "at" in t)
    }

    // --------------------------------------------------------------- parsing

    fun parse(normalizedUtterance: String): Parsed? {
        val tokens = normalizedUtterance.split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val ampm = meridiemOf(tokens)

        // Search after the last "for"/"at" when present ("alarm for 5:30").
        val startIdx = (tokens.indexOfLast { it == "for" || it == "at" })
            .takeIf { it >= 0 }?.plus(1) ?: 0
        val scope = tokens.subList(startIdx, tokens.size)
        val scopeOff = startIdx

        parseDigits(scope)?.let { (h, m) -> return Parsed(h, m, resolveAmPm(h, m, ampm, tokens)) }
        parseWords(scope, scopeOff, tokens)?.let { return it }
        // Fall back to searching the whole utterance.
        parseDigits(tokens)?.let { (h, m) -> return Parsed(h, m, resolveAmPm(h, m, ampm, tokens)) }
        parseWords(tokens, 0, tokens)?.let { return it }
        return null
    }

    private fun resolveAmPm(hour: Int, minute: Int, ampm: Boolean?, allTokens: List<String>): Boolean? {
        if (ampm != null) return ampm
        if (hour > 12) return null // 24-hour input, meridiem hints don't apply
        return when {
            "morning" in allTokens -> true
            "evening" in allTokens || "afternoon" in allTokens -> false
            "night" in allTokens -> hour != 12 // 12:30 at night = 00:30 (am)
            else -> null
        }
    }

    private fun meridiemOf(tokens: List<String>): Boolean? {
        for (i in tokens.indices) {
            val t = tokens[i]
            if (t == "am" || t == "pm") return t == "am"
            if ((t == "a" || t == "p") && tokens.getOrNull(i + 1) == "m") return t == "a"
        }
        return null
    }

    /** Digit forms: "5 30", "17 30", "1730", "530", "7" + am/pm. */
    private fun parseDigits(scope: List<String>): Pair<Int, Int>? {
        for (i in scope.indices) {
            val tok = scope[i]
            if (!tok.all { it.isDigit() }) continue
            // H M pair ("5 30" — the colon is stripped by normalize()).
            val next = scope.getOrNull(i + 1)
            if (next != null && next.all { it.isDigit() } && next.length <= 2) {
                val h = tok.toIntOrNull() ?: continue
                val m = next.toIntOrNull() ?: continue
                if (h in 0..23 && m in 0..59) return h to m
            }
            // Compact 3–4 digit ("530", "1730").
            if (tok.length in 3..4) {
                val splitAt = tok.length - 2
                val h = tok.substring(0, splitAt).toIntOrNull()
                val m = tok.substring(splitAt).toIntOrNull()
                if (h != null && m != null && h in 0..23 && m in 0..59) return h to m
            }
            // Hour only with am/pm ("7 am").
            val nxt = scope.getOrNull(i + 1)
            if (nxt == "am" || nxt == "pm") {
                val h = tok.toIntOrNull()
                if (h != null && h in 0..12) return h to 0
            }
        }
        return null
    }

    // ------------------------------------------------------------ word forms

    private val ONES = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
        "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )
    private val TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50
    )

    /** Returns (value, nextIndex) for a number (digits or words) at [index]. */
    private fun numberAt(tokens: List<String>, index: Int): Pair<Int, Int>? {
        val tok = tokens.getOrNull(index) ?: return null
        if (tok.all { it.isDigit() }) return (tok.toIntOrNull() ?: return null) to (index + 1)
        ONES[tok]?.let { return it to (index + 1) }
        TENS[tok]?.let { tens ->
            val next = tokens.getOrNull(index + 1)
            val ones = next?.let { ONES[it] }
            return if (ones != null && ones in 1..9) (tens + ones) to (index + 2)
            else tens to (index + 1)
        }
        return null
    }

    private fun parseWords(scope: List<String>, @Suppress("UNUSED_PARAMETER") offset: Int, allTokens: List<String>): Parsed? {
        for (i in scope.indices) {
            val (hour, afterHour) = numberAt(scope, i) ?: continue
            if (hour !in 0..23) continue
            // "o'clock"
            if (scope.getOrNull(afterHour) == "o" && scope.getOrNull(afterHour + 1) == "clock") {
                return Parsed(hour, 0, resolveAmPm(hour, 0, meridiemOf(allTokens), allTokens))
            }
            // "oh five" -> :05
            if (scope.getOrNull(afterHour) == "oh" || scope.getOrNull(afterHour) == "o") {
                val (m, _) = numberAt(scope, afterHour + 1) ?: continue
                if (m in 0..59) {
                    return Parsed(hour, m, resolveAmPm(hour, m, meridiemOf(allTokens), allTokens))
                }
                continue
            }
            // Plain minute number ("thirty", "twenty five", "5").
            val minutePair = numberAt(scope, afterHour)
            if (minutePair != null && minutePair.first in 0..59) {
                val m = minutePair.first
                return Parsed(hour, m, resolveAmPm(hour, m, meridiemOf(allTokens), allTokens))
            }
            // Hour only, with am/pm right after ("seven pm").
            val nxt = scope.getOrNull(afterHour)
            if (nxt == "am" || nxt == "pm") {
                return Parsed(hour, 0, nxt == "am")
            }
        }
        return null
    }

    // ------------------------------------------------------------ resolution

    /**
     * Next trigger instant (epoch ms) for [parsed] after [now].
     * A 20-second buffer avoids firing "right now" for a time just spoken.
     */
    fun nextTriggerMillis(parsed: Parsed, now: Calendar): Long {
        val hours: List<Int> = when {
            parsed.ampmIsAm != null && parsed.spokenHour in 0..12 ->
                listOf(if (parsed.ampmIsAm) parsed.spokenHour % 12 else parsed.spokenHour % 12 + 12)
            parsed.spokenHour > 12 -> listOf(parsed.spokenHour)
            else -> listOf(parsed.spokenHour % 12, parsed.spokenHour % 12 + 12)
        }
        val earliest = now.timeInMillis + 20_000
        for (dayOffset in 0..1) {
            for (h in hours) {
                val cal = (now.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, dayOffset)
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, parsed.minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis > earliest) return cal.timeInMillis
            }
        }
        // Unreachable in practice (tomorrow always qualifies), kept for safety.
        val cal = (now.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, hours.first())
            set(Calendar.MINUTE, parsed.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /** "today at 8:30 AM" / "tomorrow at 5:30 PM" / "Monday at 7:00 AM". */
    fun describe(triggerMillis: Long, now: Calendar): String {
        val cal = Calendar.getInstance().apply { timeInMillis = triggerMillis }
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(cal.time)
        val dayDiff = daysBetween(now, cal)
        return when (dayDiff) {
            0 -> "today at $time"
            1 -> "tomorrow at $time"
            else -> SimpleDateFormat("EEEE", Locale.getDefault()).format(cal.time) + " at $time"
        }
    }

    private fun daysBetween(a: Calendar, b: Calendar): Int {
        fun startOfDay(c: Calendar) = (c.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val diffMs = startOfDay(b).timeInMillis - startOfDay(a).timeInMillis
        return (diffMs / 86_400_000L).toInt()
    }
}
