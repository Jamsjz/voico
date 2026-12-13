# Voico

A tiny, 100% offline Android voice-calling assistant (pure Kotlin +
Jetpack Compose, minSdk 28 / targetSdk 35). A **quick click** (≤ 350 ms,
configurable 300–400 ms) on the hardware assistant key (`025d` /
`KEY_ASSISTANT`) wakes the phone, shows a minimal lock-screen overlay, and
listens for “call \<name\>”. The first call for a name asks you to pick a
number when the contact has several; after that the choice is remembered in
`SharedPreferences` and future calls are instant.

```
assist key quick-click ──getevent (Shizuku shell service)──▶ AIDL callback
                                                              │
lock-screen overlay ◀── wake + dismiss keyguard ◀───────────┘
      │
      ├─ SpeechRecognizer (EXTRA_PREFER_OFFLINE) → “call <name>”
      ├─ ContactMemory (SharedPreferences) hit? → ACTION_CALL immediately
      └─ no hit → ContactsContract query → 1 match: save + call
                                        → many: tap/voice pick → save + call
```

## Layout

| File | What it does |
|---|---|
| `app/build.gradle.kts`, `build.gradle.kts`, `settings.gradle.kts` | AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01, Shizuku `api`+`provider` 13.1.5 |
| `app/src/main/AndroidManifest.xml` | Permissions, Shizuku provider, `showWhenLocked`/`turnScreenOn` overlay activity |
| `.../IUserKeyService.aidl`, `.../IKeyEventCallback.aidl` | Binder contract between app process and Shizuku user service |
| `.../UserKeyService.kt` | Runs as shell (uid 2000); spawns `getevent -l /dev/input/event0`, parses `025d DOWN/UP`, fires on quick click, ignores long presses; falls back to `am start` as shell (Android 10+ blocks background `startActivity`) |
| `.../ContactMemory.kt` | `SharedPreferences` wrapper (`"spoken name" -> "Display|Number"`), settings (device path, duration, toggle), phone-book query helper |
| `.../AssistantOverlayActivity.kt` | Lock-screen Compose overlay, 50 ms vibration, offline `SpeechRecognizer`, optional `TextToSpeech`, disambiguation (big buttons + voice “first/second/mobile/work”), `ACTION_CALL` |
| `.../SpeakerRouter.kt` | Applies speaker/earpiece routing after dialling (`setCommunicationDevice`, retries + on-answer via `READ_PHONE_STATE`). Default from the always-speaker setting; per-call voice overrides: “…on speaker” forces loudspeaker, “…on mobile”/“…on earpiece” forces normal earpiece |
| `.../MainActivity.kt` | Bottom-tabbed UI — Home (Shizuku status/listener toggle, next-alarm summary), Alarms (manage/cancel voice-set alarms), Contacts (saved rules with delete), Settings (permissions, device path, trigger-key presets + custom code, 300–400 ms slider, always-speaker toggle) |
| `.../AlarmTime.kt`, `AlarmScheduler.kt`, `AlarmStore.kt`, `AlarmReceiver.kt`, `AlarmRingActivity.kt`, `BootReceiver.kt` | Voice alarm parsing (nearest occurrence, am/pm pinning, 24-hour), `setAlarmClock` scheduling with identical PendingIntent identity everywhere, persisted alarm list, ringing screen over the lock screen, reschedule after reboot |

## Build & install

Requires JDK 17 and Android SDK platform 35.

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

No Gradle wrapper checked in yet? Generate one once with any Gradle 8.9+:

```bash
gradle wrapper --gradle-version 8.9
```

## First run on the phone

1. Install and start **Shizuku** (the app, or Shizuku+). Start its server via
   wireless debugging / ADB as the Shizuku app instructs, e.g. on many builds:

   ```bash
   adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
   ```

2. Open **Voico** → *Request Shizuku permission* → allow.
3. Grant `READ_CONTACTS`, `CALL_PHONE`, `RECORD_AUDIO` (and
   `SYSTEM_ALERT_WINDOW` if you want it) from the Permissions card.
4. Turn on **Listen for quick click**. Default device is `/dev/input/event0`
   (verified on an Infinix X6895B, where `event0` = `gpio-keys` exposing only
   key `025d`). Verify yours with:

   ```bash
   adb shell getevent -pl            # find the device that lists 025d
   adb shell getevent -l /dev/input/event0   # press the key, watch DOWN/UP
   ```

5. Lock the phone and quick-click the assistant button → say “call \<name\>”.

## Offline speech

Recognition uses `RecognizerIntent.EXTRA_PREFER_OFFLINE = true`. For fully
offline results install an on-device recognizer such as **FUTO Voice Input**
or Google's on-device speech services/downloaded offline pack; otherwise
Android falls back to whatever recognizer is present. TTS feedback uses the
platform `TextToSpeech` engine.

## Notes & limits

- A **long** press (> the configured threshold) is deliberately ignored so
  the stock assistant behaviour is preserved.
- The shell user must be able to read the event node (it is in group
  `input` on stock Android, so ADB-started Shizuku works; some OEMs lock
  `/dev/input` down further and then root-based Shizuku is needed).
- The overlay activity is `exported` so the shell service can `am start` it
  over the lock screen; it contains no sensitive UI beyond contact names the
  user just spoke.
- Contacts are matched by a `DISPLAY_NAME LIKE %name%` query (with a
  token fallback). Nickname/phonetic matching is intentionally out of scope.

## Documentation

- **[Install & setup guide](docs/install-and-setup.md)** — installing and
  starting Shizuku, finding your button's key name / key ID / event node
  with `getevent`, and configuring Voico's trigger.
- **[User guide](docs/user-guide.md)** — tabs, voice commands for calls and
  alarms (nearest-time rule, am/pm, 24-hour), speaker routing,
  fingerprint-for-calls, permissions, and troubleshooting.

## License

MIT — see [LICENSE](LICENSE).
