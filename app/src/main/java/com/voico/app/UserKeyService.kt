package com.voico.app

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku [rikka.shizuku.Shizuku.UserService]. Runs in its own process as the
 * shell user (uid 2000) via ADB/shell privileges, so it can read
 * `/dev/input/event*` (the `input` group) even though the app itself cannot.
 *
 * It spawns `getevent -l <devicePath>` and parses stdout line by line, e.g.:
 * ```
 * /dev/input/event0: EV_KEY       025d  DOWN
 * /dev/input/event0: EV_KEY       025d  UP
 * ```
 * `025d` is `KEY_ASSISTANT`. A DOWN->UP pair lasting <= [maxDurationMs]
 * (300..400 ms, default 350) is a "quick click" and fires the callback.
 * Longer presses are ignored so the button's default long-press action
 * (usually the stock assistant) is not re-triggered by us.
 *
 * NOTE: there is deliberately no Context here — a Shizuku UserService is a
 * plain Binder stub. Everything it needs arrives via [start].
 */
class UserKeyService : IUserKeyService.Stub() {

    @Volatile private var running = false
    @Volatile private var callback: IKeyEventCallback? = null
    @Volatile private var process: Process? = null
    @Volatile private var listenerThread: Thread? = null

    @Volatile private var devicePath: String = DEFAULT_DEVICE
    @Volatile private var keyCode: String = DEFAULT_KEY_CODE
    @Volatile private var triggerMode: Int = DEFAULT_TRIGGER_MODE
    @Volatile private var longPressMs: Int = DEFAULT_LONG_PRESS_MS
    @Volatile private var maxDurationMs: Int = DEFAULT_MAX_DURATION_MS
    @Volatile private var componentName: String = ""

    // Long-press timing: fires while the key is still held.
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "voico-keytimer").apply { isDaemon = true }
    }
    @Volatile private var downActive: Boolean = false
    @Volatile private var triggeredForPress: Boolean = false
    @Volatile private var downFuture: ScheduledFuture<*>? = null

    // Rebuilt whenever start() supplies a (possibly new) key code.
    @Volatile private var keyLineRegex: Regex = buildKeyRegex(DEFAULT_KEY_CODE)

    override fun start(
        devicePath: String,
        keyCode: String,
        triggerMode: Int,
        longPressMs: Int,
        maxDurationMs: Int,
        componentName: String,
        callback: IKeyEventCallback?
    ) {
        this.devicePath = devicePath.ifBlank { DEFAULT_DEVICE }
        this.keyCode = keyCode.ifBlank { DEFAULT_KEY_CODE }
        this.keyLineRegex = buildKeyRegex(this.keyCode)
        this.triggerMode = if (triggerMode == MODE_LONG_PRESS) MODE_LONG_PRESS else MODE_QUICK_CLICK
        this.longPressMs = longPressMs.coerceIn(MIN_LONG_PRESS_MS, MAX_LONG_PRESS_MS)
        this.maxDurationMs = maxDurationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        this.componentName = componentName
        this.callback = callback
        if (running) return // already listening; new settings apply to the next press pair
        running = true
        listenerThread = Thread({ runLoop() }, "voico-getevent").apply {
            isDaemon = true
            start()
        }
    }

    override fun stop() {
        running = false
        downActive = false
        try {
            downFuture?.cancel(false)
        } catch (_: Exception) {
        }
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
    }

    override fun destroy() {
        stop()
        // Shizuku kills UserService processes via exitProcess in the stub.
        exitProcess(0)
    }

    private fun runLoop() {
        // Outer loop: if getevent dies (device unplugged, killed, ...) restart
        // it after a short pause instead of silently never listening again.
        while (running) {
            try {
                Log.i(
                    TAG,
                    "getevent -l $devicePath key=$keyCode mode=$triggerMode " +
                        "(quick<=${maxDurationMs}ms long>=${longPressMs}ms)"
                )
                val pb = ProcessBuilder("getevent", "-l", devicePath).redirectErrorStream(true)
                val proc = pb.start()
                process = proc

                var downTimestamp = 0L
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!running) break
                        val match = keyLineRegex.find(line) ?: continue
                        when (match.groupValues[1]) {
                            "DOWN" -> {
                                downTimestamp = SystemClock.elapsedRealtime()
                                downActive = true
                                triggeredForPress = false
                                if (triggerMode == MODE_LONG_PRESS) {
                                    // Fire at the threshold while still held —
                                    // the user should not wait for release.
                                    downFuture?.cancel(false)
                                    downFuture = timer.schedule({
                                        if (downActive && !triggeredForPress) {
                                            triggeredForPress = true
                                            onQuickClick()
                                        }
                                    }, longPressMs.toLong(), TimeUnit.MILLISECONDS)
                                }
                            }
                            "UP" -> {
                                downFuture?.cancel(false)
                                downActive = false
                                val duration = if (downTimestamp > 0L) {
                                    SystemClock.elapsedRealtime() - downTimestamp
                                } else 0L
                                if (triggerMode == MODE_QUICK_CLICK && downTimestamp > 0L) {
                                    if (duration <= maxDurationMs) onQuickClick()
                                    // duration > maxDurationMs: long press — ignore.
                                } else if (triggerMode == MODE_LONG_PRESS && triggeredForPress &&
                                    duration in longPressMs.toLong()..(longPressMs + 600).toLong()
                                ) {
                                    // Released shortly after we fired: on many
                                    // devices the system still classifies this
                                    // hold as a short press and turns the screen
                                    // off on release. Relaunch the overlay just
                                    // after release — its turnScreenOn wakes the
                                    // panel again instead of leaving it dark.
                                    downFuture = timer.schedule({
                                        onQuickClick(relaunch = true)
                                    }, 250, TimeUnit.MILLISECONDS)
                                }
                                downTimestamp = 0L
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // stop() destroys the process, which surfaces here as an
                // interrupted read — that is intentional, stay quiet.
                if (running) {
                    Log.w(TAG, "getevent loop failed, restarting", e)
                    try {
                        callback?.onError("getevent failed on $devicePath: ${e.message}")
                    } catch (_: Exception) {
                    }
                }
            } finally {
                process = null
            }
            if (running) {
                try {
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun onQuickClick(relaunch: Boolean = false) {
        // 1) AIDL callback into the app process (primary path: works instantly
        //    when the app/screen state allows a background start).
        try {
            callback?.onQuickClick()
        } catch (_: Exception) {
        }
        // 2) Fallback: ask the system (as shell) to start the overlay. On
        //    Android 10+ a background app process is usually blocked from
        //    startActivity(); the shell user is not. The overlay is
        //    singleTop and de-dupes launches <1.5s apart, so firing both
        //    paths is harmless.
        if (componentName.isNotBlank()) {
            try {
                val cmd = mutableListOf("am", "start", "-n", componentName)
                if (relaunch) {
                    // Tells the overlay this is a deliberate post-release
                    // relaunch (not the duplicate callback+am pair), so it
                    // must not be swallowed by its double-launch de-dupe.
                    cmd += listOf("--es", "voico_relaunch", "1")
                }
                ProcessBuilder(cmd)
                    .redirectErrorStream(true)
                    .start()
                    .waitFor()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TAG = "VoicoKeyService"
        const val DEFAULT_DEVICE = "/dev/input/event0"

        /**
         * Default trigger: long-press KEY_POWER (0074) — on phones with a
         * side power-button fingerprint sensor, the hold doubles as finger
         * placement for authentication. Quick-click KEY_ASSISTANT (025d)
         * remains available in Settings.
         */
        const val DEFAULT_KEY_CODE = "0074"
        const val MODE_QUICK_CLICK = 0
        const val MODE_LONG_PRESS = 1
        const val DEFAULT_TRIGGER_MODE = MODE_LONG_PRESS
        const val DEFAULT_LONG_PRESS_MS = 900
        const val MIN_LONG_PRESS_MS = 400
        const val MAX_LONG_PRESS_MS = 1200
        const val DEFAULT_MAX_DURATION_MS = 350
        const val MIN_DURATION_MS = 300
        const val MAX_DURATION_MS = 400

        /**
         * Normalises user input to the token getevent prints:
         *  - "KEY_ASSISTANT" / "ASSISTANT"      -> symbolic, used as-is
         *  - "0x25d", "025d", "25d" (has a-f)   -> hex
         *  - "0074" (0-padded, >=3 digits)      -> hex, getevent style
         *  - "605", "116" (plain decimal)       -> converted to hex
         */
        fun normalizeKeyToken(raw: String): String {
            val s = raw.trim().uppercase()
            if (s.isEmpty()) return DEFAULT_KEY_CODE
            // Symbolic name, full or bare: "KEY_ASSISTANT" / "ASSISTANT".
            if (s.startsWith("KEY_")) return s
            if (s.first().isLetter() && s.all { it.isLetterOrDigit() || it == '_' }) {
                return "KEY_$s"
            }
            // Numeric from here. 0x-prefixed, containing a-f, or zero-padded
            // getevent-style ("0074") => hex. Plain digits ("605") => decimal.
            val noPrefix = s.removePrefix("0X")
            val isHex = noPrefix != s ||
                noPrefix.any { it in 'A'..'F' } ||
                (noPrefix.length >= 3 && noPrefix.startsWith("0"))
            val parsed = if (isHex) noPrefix.toIntOrNull(16) else noPrefix.toIntOrNull(10)
            val value = parsed ?: return DEFAULT_KEY_CODE
            return value.toString(16)
        }

        /**
         * Line pattern for one key:
         *   "EV_KEY 025d DOWN"  /  "EV_KEY KEY_ASSISTANT DOWN"
         * For numeric codes the leading `\b0*` absorbs getevent's zero
         * padding ("0074") without matching suffixes of other codes.
         */
        fun buildKeyRegex(keyCode: String): Regex {
            val token = normalizeKeyToken(keyCode)
            val alternatives = if (token.startsWith("KEY_")) {
                token
            } else {
                // Also accept the symbolic name for known codes, in case a
                // build prints names instead of numbers.
                val name = KEY_NAMES[token.toInt(16)]
                if (name != null) """(?:0*$token|$name)""" else """0*$token"""
            }
            return Regex("""\b$alternatives\s+(DOWN|UP)\b""", RegexOption.IGNORE_CASE)
        }

        /** Symbolic names for the preset keys, used only as a regex fallback. */
        val KEY_NAMES: Map<Int, String> = mapOf(
            0x25d to "KEY_ASSISTANT",
            0x74 to "KEY_POWER",
            0x73 to "KEY_VOLUMEUP",
            0x72 to "KEY_VOLUMEDOWN",
            0xd4 to "KEY_CAMERA",
            0x66 to "KEY_HOME",
            0x9e to "KEY_BACK",
            0x8b to "KEY_MENU",
            0xd1 to "KEY_SEARCH",
            0xf2 to "KEY_VOICECOMMAND",
            0xa2 to "KEY_PLAYPAUSE",
            0x8f to "KEY_WAKEUP"
        )
    }
}
