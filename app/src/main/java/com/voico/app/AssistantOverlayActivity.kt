package com.voico.app

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.CancellationSignal
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Minimal lock-screen overlay shown after a quick click on the assistant key.
 *
 * - [setShowWhenLocked] + [setTurnScreenOn] + dismiss-keyguard request so it
 *   appears over the lock screen and wakes the display.
 * - 50 ms vibration, then immediately listens via the on-device
 *   [SpeechRecognizer] ([RecognizerIntent.EXTRA_PREFER_OFFLINE] = true, which
 *   routes to FUTO Voice Input / the Google on-device pack when installed).
 * - "call <name>" -> [ContactMemory] first, contacts second, large-button +
 *   voice disambiguation when several numbers match. The TTS chip reads the
 *   choices / the chosen contact aloud.
 */
class AssistantOverlayActivity : ComponentActivity() {

    private lateinit var memory: ContactMemory
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val handler = Handler(Looper.getMainLooper())

    private var isListening = false
    private var lastLaunchMs = 0L
    private var retriesLeft = 2

    private var pendingName: String? = null

    /** Per-call voice override ("on speaker" / "on mobile"); null = use setting. */
    private var pendingSpeaker: Boolean? = null

    // ------------------------------------------------- fingerprint auth gate
    // Calls (not alarms) require a successful fingerprint in this session
    // when the setting is on and a biometric is available/enrolled.
    // Listening starts immediately; authentication runs in parallel, and a
    // call recognised before auth completes is held until it succeeds.
    private var authGateEnabled: Boolean = false
    private var authGranted: Boolean = false
    private var authPending: Boolean = false
    private var authPromptLaunched: Boolean = false
    private var pendingCallAction: (() -> Unit)? = null
    private var authCancellation: CancellationSignal? = null

    // Compose state ------------------------------------------------------
    private var status by mutableStateOf("Listening…")
    private var heard by mutableStateOf("")
    private var choices by mutableStateOf<List<PhoneContact>>(emptyList())
    private var listeningIndicator by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        memory = ContactMemory(this)
        authGateEnabled = memory.requireAuthForCalls && BiometricHelper.isAvailable(this)

        // Show over the lock screen and wake the panel (minSdk 28, so the
        // API-27 activity methods are always available).
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        val keyguard = getSystemService(KeyguardManager::class.java)
        keyguard?.requestDismissKeyguard(this, null)

        vibrateBriefly()
        initTts()
        lastLaunchMs = android.os.SystemClock.elapsedRealtime()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                OverlayUi(
                    status = status,
                    heard = heard,
                    choices = choices,
                    listening = listeningIndicator,
                    showAuthButton = authGateEnabled && !authGranted,
                    onAuthenticate = { startAuthentication() },
                    onChoice = { index -> chooseContact(index) },
                    onCancel = { finish() }
                )
            }
        }

        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            status = "Microphone permission missing. Open Voico and grant RECORD_AUDIO."
            speak("Microphone permission is missing. Please open Voico and grant it.")
            finishDelayed(2500)
            return
        }
        // Listen FIRST, immediately — authentication runs in parallel from
        // onResume, so the user never waits for UI/auth before speaking.
        startListening()
    }

    override fun onResume() {
        super.onResume()
        if (authGateEnabled && !authGranted && !authPromptLaunched) {
            authPromptLaunched = true
            startAuthentication()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // The Shizuku service fires both the AIDL callback and `am start`;
        // ignore the duplicate launch — unless this is the deliberate
        // post-release relaunch (screen was turned off by the system when
        // the power button was released; this launch wakes it again).
        val now = android.os.SystemClock.elapsedRealtime()
        val isRelaunch = intent.getStringExtra("voico_relaunch") == "1"
        Log.i(TAG, "onNewIntent relaunch=$isRelaunch sinceLastLaunchMs=${now - lastLaunchMs}")
        if (!isRelaunch && now - lastLaunchMs < 1_500) return
        lastLaunchMs = now
        vibrateBriefly()
        // New trigger press = new session: authentication must succeed again
        // before a call in this session is placed — except a post-release
        // relaunch within seconds of a fingerprint success, which is the
        // same physical press sequence (the user already authenticated).
        authGranted = isRelaunch && (now - lastAuthSuccessElapsedMs in 0..AUTH_REUSE_WINDOW_MS)
        authPending = false
        authPromptLaunched = authGranted
        pendingCallAction = null
        resetSession()
        if (authGranted) {
            status = "Authenticated. Say “call” and a name, or set an alarm."
        }
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) startListening()
        handler.post { startAuthentication() }
    }

    override fun onDestroy() {
        try {
            authCancellation?.cancel()
        } catch (_: Exception) {
        }
        authCancellation = null
        authPending = false
        handler.removeCallbacksAndMessages(null)
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        super.onDestroy()
    }

    // -------------------------------------------------------------- session

    private fun resetSession() {
        retriesLeft = 2
        pendingName = null
        pendingSpeaker = null
        choices = emptyList()
        heard = ""
        status = "Listening… say “call” and a name, or “set an alarm for …”."
        speak("Listening. Say call and a name, or set an alarm.")
    }

    private fun startListening() {
        if (isFinishing || isDestroyed) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status = "No speech recognizer found. Install FUTO Voice Input or the Google on-device speech pack."
            speak("No speech recognizer found on this phone.")
            finishDelayed(3_000)
            return
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(recognitionListener)
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                // The whole point of the app: stay offline.
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            recognizer?.startListening(intent)
            listeningIndicator = true
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed", e)
            listeningIndicator = false
            status = "Could not start listening."
            finishDelayed(2_000)
        }
    }

    /** Parse one recognition result. Returns true if it was consumed. */
    private fun handleUtterance(rawText: String): Boolean {
        val text = memory.normalize(rawText)
        if (text.isEmpty()) return false

        // --- alarms ("set an alarm for 5:30", "alarm for 12:25", ...) ----
        if (AlarmTimeParser.isAlarmCommand(text)) {
            val parsed = AlarmTimeParser.parse(text)
            if (parsed != null) {
                setAlarm(parsed)
            } else {
                status = "I didn't hear a time. Say “set an alarm for five thirty”."
                speak("I did not hear a time. Say, set an alarm for five thirty.")
                retryListening()
            }
            return true
        }

        // --- choosing among duplicate contacts ---------------------------
        if (choices.isNotEmpty()) {
            val index = selectChoiceByVoice(text)
            if (index != null) {
                chooseContact(index)
                return true
            }
            status = "Say “first”, “second”, or the label — e.g. “mobile” or “work”."
            return true
        }

        // --- "call <name> [on speaker | on mobile]" -----------------------
        val name = parseCallCommand(text)
        if (name == null) {
            status = "Say “call” and a name — e.g. “call Mum”."
            speak("Say call and a name.")
            retryListening()
            return true
        }
        resolveName(name, speakerDirective(text))
        return true
    }

    /**
     * Per-call audio-route override spoken in the command:
     * "…on speaker" -> true, "…on mobile / on earpiece" -> false (inverse:
     * normal earpiece even when the always-speaker setting is on).
     * Checked against the full utterance before filler-stripping; the
     * "not/off speaker" forms win over plain "on speaker".
     */
    private fun speakerDirective(normalizedUtterance: String): Boolean? {
        if (SPEAKER_OFF_PHRASES.any { it in normalizedUtterance }) return false
        if (SPEAKER_ON_PHRASES.any { it in normalizedUtterance }) return true
        return null
    }

    /**
     * "please call mum" / "call mum please" / "call Rohan on speaker" -> "mum" / "rohan".
     * Null if no "call" verb. Trailing filler ("on speaker", "please", ...) is
     * stripped repeatedly — people routinely say e.g. "call Rohan on speaker",
     * and that must not turn into a search for a contact named "rohan on speaker".
     */
    private fun parseCallCommand(normalized: String): String? {
        val match = Regex("""^(?:please\s+)?call\s+(.+)$""").find(normalized) ?: return null
        var name = match.groupValues[1].trim()
        var changed = true
        while (changed) {
            changed = false
            for (suffix in TRAILING_FILLER) {
                if (name.endsWith(" $suffix")) {
                    name = name.dropLast(suffix.length + 1).trim()
                    changed = true
                }
            }
            if (name == "please") { name = ""; changed = true }
        }
        return name.ifBlank { null }
    }

    /** ["rohan on speaker", "rohan on", "rohan"] — longest first. */
    private fun nameCandidates(name: String): List<String> {
        val tokens = name.split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return (tokens.size downTo 1).map { tokens.subList(0, it).joinToString(" ") }
    }

    private fun resolveName(name: String, speakerDirective: Boolean? = null) {
        retriesLeft = 2
        pendingSpeaker = speakerDirective
        val candidates = nameCandidates(name)

        // 1) Memory first — try the full phrase, then progressively shorter
        //    forms ("rohan on speaker" -> "rohan on" -> "rohan"), so a saved
        //    rule still hits even if the recognised utterance had extra words.
        for (candidate in candidates) {
            memory.find(candidate)?.let { saved ->
                pendingName = candidate
                placeCall(saved.displayName, saved.number)
                return
            }
        }

        // 2) Ask the phone book, longest candidate first.
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
            status = "Contacts permission missing. Open Voico and grant READ_CONTACTS."
            speak("Contacts permission is missing. Please open Voico and grant it.")
            finishDelayed(2_500)
            return
        }

        var matchedName = name
        var matches: List<PhoneContact> = emptyList()
        for (candidate in candidates) {
            matches = try {
                queryPhoneContacts(this, candidate)
            } catch (e: SecurityException) {
                Log.w(TAG, "contact query denied", e)
                emptyList()
            }
            if (matches.isNotEmpty()) {
                matchedName = candidate
                break
            }
        }
        pendingName = matchedName

        when {
            matches.isEmpty() -> {
                status = "No contact matching “$matchedName”."
                speak("No contact matching $matchedName.")
                finishDelayed(1_800)
            }
            matches.size == 1 -> {
                val c = matches.single()
                memory.save(matchedName, c.displayName, c.number)
                placeCall(c.displayName, c.number)
            }
            else -> {
                choices = matches
                val spoken = matches.mapIndexed { i, c ->
                    "${ordinalWord(i + 1)} ${c.displayName}, ${c.label.ifBlank { "number" }}"
                }.joinToString(". ")
                status = "Which “$matchedName”? Tap or say first, second, or the label."
                speak("I found ${matches.size} matches for $matchedName. $spoken.")
                startListening()
            }
        }
    }

    /** Voice selection: "first" / "second" / "1" / "mobile" / "work" / full name. */
    private fun selectChoiceByVoice(normalized: String): Int? {
        val words = normalized.split(" ").filter { it.isNotEmpty() }
        val first = words.firstOrNull() ?: return null

        ordinalWords[first]?.let { idx -> if (idx in choices.indices) return idx }
        first.toIntOrNull()?.let { n -> if (n - 1 in choices.indices) return n - 1 }

        // Label match ("mobile", "work", "home", ...) — whole utterance or any word.
        choices.indices.firstOrNull { i ->
            val label = choices[i].label.lowercase()
            label.isNotEmpty() && (label == normalized || label.split(" ").any { it in words })
        }?.let { return it }

        // Spoken (partial) display name.
        choices.indices.firstOrNull { i ->
            val display = memory.normalize(choices[i].displayName)
            display == normalized || normalized in display || display in normalized
        }?.let { return it }

        return null
    }

    private fun chooseContact(index: Int) {
        val chosen = choices.getOrNull(index) ?: return
        val name = pendingName
        choices = emptyList()
        if (name != null) memory.save(name, chosen.displayName, chosen.number)
        isListening = false
        listeningIndicator = false
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        placeCall(chosen.displayName, chosen.number)
    }

    /**
     * Call entry point — the security gate. When fingerprint authentication
     * is required and has not succeeded yet in this session, the dial is
     * held (in [pendingCallAction]) until it does; listening/recognition
     * already happened in parallel. Alarms never pass through here.
     */
    private fun placeCall(displayName: String, number: String) {
        if (authGateEnabled && !authGranted) {
            pendingCallAction = { dialNow(displayName, number) }
            status = "Fingerprint needed to call $displayName."
            speak("Fingerprint needed to call $displayName")
            authPromptLaunched = true
            startAuthentication()
            return
        }
        dialNow(displayName, number)
    }

    private fun dialNow(displayName: String, number: String) {
        isListening = false
        listeningIndicator = false
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        // Voice override ("on speaker"/"on mobile") beats the settings toggle.
        val onSpeaker = pendingSpeaker ?: memory.alwaysSpeaker
        status = "Calling $displayName…"
        speak("Calling $displayName.")
        // Small delay so the TTS announcement is actually heard.
        handler.postDelayed({
            if (isFinishing) return@postDelayed
            val tel = Uri.parse("tel:" + Uri.encode(number.trim()))
            val intent = if (hasPermission(Manifest.permission.CALL_PHONE)) {
                Intent(Intent.ACTION_CALL, tel)
            } else {
                // No CALL_PHONE yet: fall back to the dialer with the number typed.
                Intent(Intent.ACTION_DIAL, tel)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(intent)
                SpeakerRouter.schedule(this@AssistantOverlayActivity, onSpeaker)
            } catch (e: Exception) {
                Log.w(TAG, "call intent failed", e)
                status = "Could not place the call."
                finishDelayed(1_500)
                return@postDelayed
            }
            finish()
        }, 700)
    }

    /**
     * Sets an alarm-clock alarm for the next occurrence of [parsed]
     * (see [AlarmTimeParser] for the am/pm, 24-hour and nearest rules).
     * setAlarmClock needs no exact-alarm permission and wakes the device.
     */
    private fun setAlarm(parsed: AlarmTimeParser.Parsed) {
        val now = java.util.Calendar.getInstance()
        val triggerMillis = AlarmTimeParser.nextTriggerMillis(parsed, now)
        val description = AlarmTimeParser.describe(triggerMillis, now)

        isListening = false
        listeningIndicator = false
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }

        try {
            val alarmManager = getSystemService(AlarmManager::class.java)
                ?: throw IllegalStateException("no AlarmManager")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !alarmManager.canScheduleExactAlarms()
            ) {
                Log.w(TAG, "exact alarms not permitted (SCHEDULE_EXACT_ALARM/USE_EXACT_ALARM)")
                status = "Exact-alarm permission is off. Open Voico → Permissions → Exact alarms, then try again."
                speak("Exact alarm permission is off. Open Voico, grant exact alarms, then try again.")
                finishDelayed(2_500)
                return
            }
            AlarmScheduler.schedule(this, triggerMillis)
            AlarmStore(this).save(triggerMillis)
            status = "Alarm set for $description."
            speak("Alarm set for $description.")
            Log.i(TAG, "alarm set: $description (trigger=$triggerMillis)")
        } catch (e: Exception) {
            Log.w(TAG, "setAlarmClock failed", e)
            status = "Could not set the alarm."
            speak("Sorry, I could not set the alarm.")
        }
        finishDelayed(2_000)
    }

    private fun retryListening() {
        if (retriesLeft-- > 0) {
            handler.postDelayed({ if (!isFinishing) startListening() }, 350)
        } else {
            status = "I did not catch that. Press the button and try again."
            speak("I did not catch that.")
            finishDelayed(1_800)
        }
    }

    private fun finishDelayed(ms: Long) {
        handler.postDelayed({ if (!isFinishing) finish() }, ms)
    }

    // ------------------------------------------------------ authentication

    /**
     * Shows the system fingerprint prompt. Runs in parallel with listening:
     * recognition continues while this is up, and a call recognised in the
     * meantime is released by [authCallback] on success. No-op when the
     * gate is disabled, already granted, or a prompt is already showing.
     */
    private fun startAuthentication() {
        if (!authGateEnabled || authGranted || authPending || isFinishing || isDestroyed) return
        try {
            val executor = mainExecutor
            val builder = BiometricPrompt.Builder(this)
                .setTitle("Authenticate to call")
                .setSubtitle("Touch the fingerprint sensor — alarms don't need this")
                .setNegativeButton("Cancel", executor) { _, _ -> /* error callback handles it */ }
                .setConfirmationRequired(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                )
            }
            val signal = CancellationSignal()
            authCancellation = signal
            authPending = true
            authPromptLaunched = true
            builder.build().authenticate(signal, executor, authCallback)
            Log.i(TAG, "biometric prompt shown (gate=$authGateEnabled)")
        } catch (e: Exception) {
            authPending = false
            Log.w(TAG, "biometric prompt failed to start", e)
            failPendingCall("Fingerprint authentication is unavailable.")
        }
    }

    private val authCallback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            authPending = false
            authGranted = true
            lastAuthSuccessElapsedMs = android.os.SystemClock.elapsedRealtime()
            Log.i(TAG, "fingerprint authenticated")
            val action = pendingCallAction
            pendingCallAction = null
            if (action != null) {
                action.invoke()
            } else {
                status = "Authenticated. Say “call” and a name, or set an alarm."
                if (!isListening && choices.isEmpty() && !isFinishing) startListening()
            }
        }

        override fun onAuthenticationFailed() {
            // Single attempt didn't match; the prompt stays up. Keep waiting.
            status = "Fingerprint didn't match — try again."
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            authPending = false
            authGranted = false
            Log.w(TAG, "biometric error code=$errorCode msg=$errString")
            when (errorCode) {
                ERROR_NEGATIVE_BUTTON, // 13: user tapped the negative button
                BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> {
                    authPromptLaunched = false
                    failPendingCall("Authentication cancelled. Call cancelled.")
                }
                BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT,
                BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> {
                    authPromptLaunched = false
                    failPendingCall("Too many attempts. Call cancelled — wait, then authenticate from the button below.")
                }
                else -> {
                    authPromptLaunched = false
                    failPendingCall("Authentication failed. Call cancelled.")
                }
            }
        }
    }

    private fun failPendingCall(message: String) {
        val hadPending = pendingCallAction != null
        pendingCallAction = null
        if (hadPending) {
            status = message
            speak(message)
            finishDelayed(2_000)
        } else {
            // No call was waiting (e.g. user cancelled at trigger time):
            // keep listening — alarms still work ungated; a later call
            // command will re-prompt via the gate / Authenticate button.
            status = "Authentication needed for calls. Alarms still work."
        }
    }

    // ------------------------------------------------------------ recognizer

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            isListening = true
            listeningIndicator = true
            if (choices.isEmpty()) status = "Listening… say “call” and a name."
        }

        override fun onBeginningOfSpeech() {
            isListening = true
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            isListening = false
            listeningIndicator = false
        }

        override fun onError(error: Int) {
            isListening = false
            listeningIndicator = false
            Log.w(TAG, "SpeechRecognizer error=$error")
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    status = "Microphone permission missing. Open Voico and grant RECORD_AUDIO."
                    finishDelayed(2_500)
                }
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    status = if (choices.isNotEmpty())
                        "Say “first”, “second”, or the label."
                    else
                        "Didn't catch that — say “call” and a name."
                    retryListening()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> retryListening()
                else -> {
                    status = "Speech recognition failed (error $error)."
                    finishDelayed(2_000)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            listeningIndicator = false
            val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                .orEmpty()
            heard = texts.firstOrNull().orEmpty()
            Log.i(TAG, "heard: $heard (alternatives=$texts)")
            val consumed = texts.any { handleUtterance(it) }
            if (!consumed) retryListening()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val texts = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            heard = texts?.firstOrNull().orEmpty()
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    // ------------------------------------------------------------------ misc

    private fun initTts() {
        tts = TextToSpeech(this) { result ->
            ttsReady = result == TextToSpeech.SUCCESS
            if (ttsReady) {
                try {
                    tts?.language = Locale.getDefault()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) return
        try {
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voico-$text")
        } catch (_: Exception) {
        }
    }

    private fun vibrateBriefly() {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VibratorManager::class.java))?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "VoicoOverlay"

        /**
         * Last successful fingerprint authentication (elapsed realtime).
         * A post-release relaunch within this window keeps the grant, so
         * the screen-off-on-release quirk doesn't force a second unlock.
         */
        @Volatile private var lastAuthSuccessElapsedMs: Long = -1

        private const val AUTH_REUSE_WINDOW_MS = 15_000L

        /** BiometricPrompt error code for the negative button (not exposed as a constant). */
        private const val ERROR_NEGATIVE_BUTTON = 13

        /** Spoken trailing phrases that are instructions, not part of a name. */
        private val TRAILING_FILLER = listOf(
            "not on speakerphone", "not on speaker",
            "on speakerphone", "on loudspeaker", "on speaker",
            "via speakerphone", "via speaker", "on loud speaker",
            "on earpiece", "on handset", "on mobile",
            "please now", "please"
        )

        /** Utterance fragments meaning "normal earpiece" — checked first. */
        private val SPEAKER_OFF_PHRASES = listOf(
            "not on speaker", "without speaker", "off speaker", "no speaker",
            "on mobile", "on earpiece", "on handset"
        )

        /** Utterance fragments meaning "loudspeaker". */
        private val SPEAKER_ON_PHRASES = listOf(
            "on speaker", "on speakerphone", "on loudspeaker",
            "on loud speaker", "via speaker"
        )
        private val ordinalWords = mapOf(
            "first" to 0, "one" to 0, "1st" to 0,
            "second" to 1, "two" to 1, "2nd" to 1,
            "third" to 2, "three" to 2, "3rd" to 2,
            "fourth" to 3, "four" to 3, "4th" to 3,
            "fifth" to 4, "five" to 4, "5th" to 4
        )

        private fun ordinalWord(n: Int): String = when (n) {
            1 -> "First,"
            2 -> "Second,"
            3 -> "Third,"
            4 -> "Fourth,"
            5 -> "Fifth,"
            else -> "$n,"
        }
    }
}

// ---------------------------------------------------------------------- UI

@Composable
private fun OverlayUi(
    status: String,
    heard: String,
    choices: List<PhoneContact>,
    listening: Boolean,
    showAuthButton: Boolean,
    onAuthenticate: () -> Unit,
    onChoice: (Int) -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0B10))
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(48.dp))
        Text(
            text = "VOICO",
            color = Color(0xFF8AB4FF),
            fontSize = 15.sp,
            letterSpacing = 4.sp
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = if (listening) "● Listening" else "●",
            color = if (listening) Color(0xFF7BD88F) else Color(0xFF555566),
            fontSize = 16.sp
        )
        Spacer(Modifier.height(28.dp))
        Text(
            text = status,
            color = Color.White,
            fontSize = 26.sp,
            lineHeight = 34.sp,
            textAlign = TextAlign.Center
        )
        if (heard.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "“$heard”",
                color = Color(0xFFAAAAAA),
                fontSize = 17.sp,
                fontStyle = FontStyle.Italic,
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.height(28.dp))

        if (showAuthButton) {
            Button(
                onClick = onAuthenticate,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(bottom = 16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF1D3557),
                    contentColor = Color.White
                )
            ) {
                Text("Authenticate with fingerprint", fontSize = 19.sp)
            }
        }

        choices.forEachIndexed { index, contact ->
            Button(
                onClick = { onChoice(index) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .padding(bottom = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF1D3557),
                    contentColor = Color.White
                )
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "${index + 1}. ${contact.displayName}",
                        fontSize = 21.sp
                    )
                    val sub = listOf(contact.label, contact.number)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (sub.isNotEmpty()) {
                        Text(text = sub, fontSize = 15.sp, color = Color(0xFFB9CBE8))
                    }
                }
            }
        }

        Spacer(Modifier.weight(1f))
        TextButton(onClick = onCancel) {
            Text("Cancel", color = Color(0xFF8AB4FF), fontSize = 18.sp)
        }
        Spacer(Modifier.height(24.dp))
    }
}
