package com.voico.app

import android.content.Context
import android.content.SharedPreferences
import android.provider.ContactsContract

/** A saved rule: spoken name -> who to call. Persisted in SharedPreferences. */
data class SavedContact(
    val spokenName: String,
    val displayName: String,
    val number: String
)

/** One row from ContactsContract.CommonDataKinds.Phone. */
data class PhoneContact(
    val displayName: String,
    val number: String,
    /** "mobile" | "work" | "home" | custom label (lowercase, may be ""). */
    val label: String
)

/**
 * Dead-simple persistent memory on top of SharedPreferences — no Room/SQLite.
 *
 * Contacts are stored as:  key   = "contact:" + normalized(spokenName)
 *                          value = "Display Name|Phone Number"
 * The "contact:" prefix keeps settings keys (device path, click duration,
 * listener toggle) in the same prefs file out of the saved-contacts list.
 */
class ContactMemory(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ names

    /**
     * Lowercase, drop punctuation, collapse whitespace.
     * "  Call   MUM! " -> "call mum" (callers strip the verb themselves).
     * Unicode letters are kept, so accented names survive.
     */
    fun normalize(raw: String): String =
        raw.lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    // --------------------------------------------------------------- contacts

    fun find(spokenName: String): SavedContact? {
        val key = normalize(spokenName)
        if (key.isEmpty()) return null
        val value = prefs.getString(CONTACT_PREFIX + key, null) ?: return null
        val parts = value.split("|", limit = 2)
        if (parts.size != 2) return null
        return SavedContact(spokenName = key, displayName = parts[0], number = parts[1])
    }

    fun save(spokenName: String, displayName: String, number: String) {
        val key = normalize(spokenName)
        if (key.isEmpty() || number.isBlank()) return
        prefs.edit()
            .putString(CONTACT_PREFIX + key, "$displayName|$number")
            .apply()
    }

    fun delete(spokenName: String) {
        prefs.edit().remove(CONTACT_PREFIX + normalize(spokenName)).apply()
    }

    fun all(): List<SavedContact> =
        prefs.all.entries
            .filter { it.key.startsWith(CONTACT_PREFIX) }
            .mapNotNull { (k, v) ->
                val value = v as? String ?: return@mapNotNull null
                val parts = value.split("|", limit = 2)
                if (parts.size != 2) null else SavedContact(
                    spokenName = k.removePrefix(CONTACT_PREFIX),
                    displayName = parts[0],
                    number = parts[1]
                )
            }
            .sortedBy { it.spokenName }

    // --------------------------------------------------------------- settings

    /** Watched key as entered by the user ("025d" default, "605", "KEY_POWER"...). */
    var keyCode: String
        get() = prefs.getString(KEY_KEY_CODE, UserKeyService.DEFAULT_KEY_CODE)
            ?.trim()
            ?.ifBlank { UserKeyService.DEFAULT_KEY_CODE }
            ?: UserKeyService.DEFAULT_KEY_CODE
        set(value) {
            prefs.edit()
                .putString(KEY_KEY_CODE, value.trim().ifBlank { UserKeyService.DEFAULT_KEY_CODE })
                .apply()
        }

    var devicePath: String
        get() {
            val stored = prefs.getString(KEY_DEVICE, null)?.trim()
            if (!stored.isNullOrBlank()) return stored
            // No explicit device chosen: pair the default power-button
            // trigger with the pmic-keys node where KEY_POWER lives on
            // common MediaTek devices; other keys use the gpio-keys default.
            return if (UserKeyService.normalizeKeyToken(keyCode) == "74") {
                POWER_KEY_DEFAULT_DEVICE
            } else {
                UserKeyService.DEFAULT_DEVICE
            }
        }
        set(value) {
            prefs.edit().putString(KEY_DEVICE, value).apply()
        }

    /** 0 = quick click, 1 = long press (default: long-press power button). */
    var triggerMode: Int
        get() = prefs.getInt(KEY_TRIGGER_MODE, UserKeyService.DEFAULT_TRIGGER_MODE)
            .let { if (it == UserKeyService.MODE_LONG_PRESS) it else UserKeyService.MODE_QUICK_CLICK }
        set(value) {
            prefs.edit().putInt(KEY_TRIGGER_MODE, value).apply()
        }

    var longPressMs: Int
        get() = prefs.getInt(KEY_LONG_PRESS_MS, UserKeyService.DEFAULT_LONG_PRESS_MS)
            .coerceIn(UserKeyService.MIN_LONG_PRESS_MS, UserKeyService.MAX_LONG_PRESS_MS)
        set(value) {
            prefs.edit()
                .putInt(
                    KEY_LONG_PRESS_MS,
                    value.coerceIn(UserKeyService.MIN_LONG_PRESS_MS, UserKeyService.MAX_LONG_PRESS_MS)
                )
                .apply()
        }

    /**
     * When true (default) and a fingerprint is available/enrolled, placing a
     * call requires a successful fingerprint authentication in this session.
     * Alarms are never gated.
     */
    var requireAuthForCalls: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_AUTH, true)
        set(value) {
            prefs.edit().putBoolean(KEY_REQUIRE_AUTH, value).apply()
        }

    var maxDurationMs: Int
        get() = prefs.getInt(KEY_DURATION, UserKeyService.DEFAULT_MAX_DURATION_MS)
            .coerceIn(UserKeyService.MIN_DURATION_MS, UserKeyService.MAX_DURATION_MS)
        set(value) {
            prefs.edit()
                .putInt(
                    KEY_DURATION,
                    value.coerceIn(UserKeyService.MIN_DURATION_MS, UserKeyService.MAX_DURATION_MS)
                )
                .apply()
        }

    var listenerEnabled: Boolean
        get() = prefs.getBoolean(KEY_LISTENER_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LISTENER_ENABLED, value).apply()
        }

    /** Default audio route for placed calls. A spoken "on speaker" / "on
     *  mobile" in the command overrides this for that one call. */
    var alwaysSpeaker: Boolean
        get() = prefs.getBoolean(KEY_ALWAYS_SPEAKER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALWAYS_SPEAKER, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "voico"
        private const val CONTACT_PREFIX = "contact:"
        private const val KEY_DEVICE = "meta_device_path"
        private const val KEY_KEY_CODE = "meta_key_code"
        private const val KEY_TRIGGER_MODE = "meta_trigger_mode"
        private const val KEY_LONG_PRESS_MS = "meta_long_press_ms"
        private const val KEY_REQUIRE_AUTH = "meta_require_auth"

        /** mtk-pmic-keys node carrying KEY_POWER on common devices. */
        private const val POWER_KEY_DEFAULT_DEVICE = "/dev/input/event1"
        private const val KEY_DURATION = "meta_max_duration_ms"
        private const val KEY_LISTENER_ENABLED = "meta_listener_enabled"
        private const val KEY_ALWAYS_SPEAKER = "meta_always_speaker"
    }
}

/**
 * Query the phone book for contacts whose display name contains [query]
 * (case-insensitive LIKE on the full name). Falls back to checking whether
 * every spoken token appears in the name. Deduplicated by number, best
 * matches (name starting with the query) first.
 *
 * Requires READ_CONTACTS. Returns an empty list when not granted.
 */
fun queryPhoneContacts(context: Context, query: String): List<PhoneContact> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()

    val projection = arrayOf(
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER,
        ContactsContract.CommonDataKinds.Phone.TYPE,
        ContactsContract.CommonDataKinds.Phone.LABEL
    )

    fun read(cursor: android.database.Cursor): List<PhoneContact> {
        val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
        val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
        val out = mutableListOf<PhoneContact>()
        while (cursor.moveToNext()) {
            val name = cursor.getString(nameIdx).orEmpty()
            val number = cursor.getString(numIdx).orEmpty()
            if (name.isBlank() || number.isBlank()) continue
            val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else -1
            val custom = if (labelIdx >= 0) cursor.getString(labelIdx).orEmpty() else ""
            out.add(PhoneContact(name, number, labelFor(type, custom)))
        }
        return out
    }

    val resolver = context.contentResolver
    val results = mutableListOf<PhoneContact>()

    // Pass 1: SQL LIKE %query%
    resolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        projection,
        "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
        arrayOf("%$q%"),
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
    )?.use { results += read(it) }

    // Pass 2 (only if pass 1 found nothing): every spoken token in the name.
    if (results.isEmpty()) {
        val tokens = q.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.size > 1) {
            resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val all = read(cursor)
                results += all.filter { c ->
                    val n = c.displayName.lowercase()
                    tokens.all { it.lowercase() in n }
                }
            }
        }
    }

    // Pass 3 (only if still nothing): fuzzy token match for misrecognitions
    // like "rohin"/"rowan" for "rohan". Every query token must be within a
    // small edit distance of some name token (or a prefix of it).
    if (results.isEmpty()) {
        val qTokens = q.lowercase().split(Regex("""\s+""")).filter { it.length >= 3 }
        if (qTokens.isNotEmpty()) {
            resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                results += read(cursor).filter { c ->
                    val nameTokens = c.displayName.lowercase()
                        .split(Regex("""[^\p{L}\p{N}]+"""))
                        .filter { it.isNotEmpty() }
                    qTokens.all { qt ->
                        nameTokens.any { nt ->
                            nt == qt || nt.startsWith(qt) || qt.startsWith(nt) ||
                                editDistance(qt, nt) <= if (minOf(qt.length, nt.length) <= 5) 1 else 2
                        }
                    }
                }
            }
        }
    }

    return results
        .distinctBy { it.number.filter(Char::isDigit) }
        .sortedWith(
            compareBy<PhoneContact> { c ->
                if (c.displayName.lowercase().startsWith(q.lowercase())) 0 else 1
            }.thenBy { it.displayName.lowercase() }
        )
}

/** Plain Levenshtein distance (small strings only — names/tokens). */
private fun editDistance(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
        curr[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
        }
        val swap = prev; prev = curr; curr = swap
    }
    return prev[b.length]
}

private fun labelFor(type: Int, customLabel: String): String = when (type) {
    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "mobile"
    ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "work"
    ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "home"
    ContactsContract.CommonDataKinds.Phone.TYPE_MAIN -> "main"
    ContactsContract.CommonDataKinds.Phone.TYPE_FAX_HOME -> "fax"
    ContactsContract.CommonDataKinds.Phone.TYPE_FAX_WORK -> "work fax"
    ContactsContract.CommonDataKinds.Phone.TYPE_PAGER -> "pager"
    ContactsContract.CommonDataKinds.Phone.TYPE_OTHER -> "other"
    else -> customLabel.lowercase().ifBlank { "other" }
}
