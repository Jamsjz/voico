# Voico user guide

Voico is an offline voice assistant: press a hardware button (by default,
**long-press the power button**) and, without unlocking anything first, it
wakes the phone, starts listening, and can place a call to a named contact
or set an alarm — entirely with on-device speech recognition.

Installing Shizuku and choosing your trigger key/device is covered in
[install-and-setup.md](install-and-setup.md). This guide covers daily use.

## The four tabs (bottom bar)

| Tab | What’s there |
|---|---|
| **Home** | Shizuku status + permission request, the main **listener toggle**, the **Require fingerprint to call** toggle, and a “Next alarm” summary |
| **Alarms** | every upcoming alarm with its date/time, **Cancel** per alarm, **Cancel all**, and the exact-alarm permission prompt if needed |
| **Contacts** | your saved spoken-name → number rules (e.g. “rohan → Rohan 980-…”) with **Delete** |
| **Settings** | all runtime permissions, input device path, trigger-key presets + custom code, trigger style (long press / quick click) and duration, **Save settings**, always-on-speaker toggle, fingerprint-for-calls toggle |

## Triggering the assistant

**Long press (default):** hold the configured key (power, ≥900 ms by
default). Voico fires *while you are still holding*, so the overlay appears
immediately. On phones whose system treats a quick release as “screen off”,
Voico automatically relaunches itself ~250 ms after you release in that
window — you may see a brief flicker, but the screen should stay on with
the assistant listening. Note the stock power menu may flash behind Voico;
Android does not let apps suppress the power-button system menu.

**Quick click:** press and release the configured key within the chosen
limit (300–400 ms, default 350 ms). Longer presses are ignored, so the
button’s normal long-press behaviour (e.g. the stock assistant) is left
alone.

Either way: the screen wakes over the lock screen, the phone vibrates
50 ms, and listening starts **immediately** — no unlocking, no waiting for
UI. Say your command, e.g. “call Rohan” or “set an alarm for 7:30”.

## Voice commands

### Calls — “call \<name\>”

- “Call Rohan”, “please call Mum”, “call Rohan please” all work; filler
  words are stripped before lookup.
- **First time for a name:** Voico searches your contacts.
  - One match → it is saved automatically and called.
  - Several matches → large tap buttons appear *and* you can answer by
    voice: “first”, “second”, “mobile”, “work”, … Your pick is saved, so
    that spoken name calls that number instantly from then on.
  - Saved names live in the **Contacts** tab; delete a rule there to make
    Voico ask again next time.
- Matching is forgiving: trailing phrases are stripped (“call Rohan on
  speaker” still finds Rohan), progressively shorter name forms are tried,
  and near-miss spellings (“rohin” for “rohan”) get a fuzzy match.

**Speaker routing per call** — add a direction to the sentence:

| You say | Result |
|---|---|
| “call Rohan” | uses the **Always put calls on speaker** setting (Settings tab) |
| “call Rohan **on speaker**” | loudspeaker for this call (also “on speakerphone”, “on loudspeaker”) |
| “call Rohan **on mobile**” | normal earpiece for this call, even if the toggle is on (also “on earpiece”, “on handset”, “not on speaker”) |

Voico confirms with text-to-speech (“Calling Rohan”) and applies the audio
route when dialling, again while connecting, and when the call is answered.

### Alarms — “set an alarm for \<time\>”

“Set an alarm for 5:30”, “alarm for 12:25”, and “wake me at seven” all work.
Digits and words are both accepted (“five thirty”, “eight oh five”,
“seven o’clock”, “seventeen thirty”).

How the time is resolved:

| You say | Meaning |
|---|---|
| “8:30” with no am/pm | the **nearest** occurrence: morning if that is still ahead today, otherwise this evening — at 1 PM, “8:30” means **tonight 8:30 PM**; at 7 AM it means **today 8:30 AM** |
| “8:30 pm” / “8:30 am” | pinned to that meridiem (12 am = early morning, 12 pm = noon), today or tomorrow whichever is next |
| “8:30 in the evening/morning” | treated like pm/am |
| “17:30”, “13:45”, “0530” | 24-hour time, used as-is |

Voico speaks the result back (“Alarm set for tomorrow at 5:30 AM”) and the
alarm appears in the **Alarms** tab, where you can cancel it. Alarms use
the exact-alarm API (an alarm-clock icon is normal), ring on a full-screen
lock-screen page with sound + vibration and a **Dismiss** button, and are
automatically rescheduled after a reboot.

## Fingerprint authentication for calls

Placing a call from a locked phone is the powerful part — and the risky
one. With **Require fingerprint to call** on (Home tab; only active when a
fingerprint is available and enrolled, e.g. an in-power-button sensor):

- Listening still starts instantly and the fingerprint prompt runs **in
  parallel** — speak right away, don’t wait for the prompt.
- If you say a call command before authenticating, Voico holds it and dials
  the instant your fingerprint succeeds (keep your finger on the sensor;
  you can also tap **Authenticate with fingerprint** in the overlay).
- Cancel/fail/lockout drops the held call (“Authentication cancelled”) —
  but you stay in the session, so alarms still work.
- **Alarms never require authentication**, in any mode.

Turn the toggle off to return to the old instant-call behaviour.

## Permissions at a glance

| Permission | Needed for |
|---|---|
| Microphone | all voice commands |
| Read contacts | finding who to call the first time |
| Call directly | placing calls without opening the dialer |
| Phone state | applying speaker routing exactly when answered |
| Exact alarms | voice-set alarms firing on time (via the Alarms & reminders toggle) |
| Notifications | alarm fallback notification |
| Draw over other apps | overlay behaviour on some Android versions |

## Troubleshooting

| Symptom | Likely cause & fix |
|---|---|
| Nothing happens when I press the button | Listener toggle off, Shizuku server not running (Home tab shows status), or key/device mismatch. Re-check with `adb shell getevent -pl` (see setup guide §3), fix Settings, tap **Save settings**. |
| Assistant opens but I hear nothing / no listening | Microphone permission missing, or you spoke before the “Listening” prompt finished — wait for the prompt, then speak. |
| Screen turns off when I release a long-press | Your hold was in the gap the system counts as a short press. Hold a bit longer (raise the long-press slider towards 900–1200 ms); Voico also relaunches itself after such a release. |
| “No contact matching …” | The recognised name didn’t match any contact (check the Contacts tab for saved rules). Try saying the contact’s first name only; delete a wrong saved rule so Voico re-asks. |
| Call goes to earpiece/speaker unexpectedly | Check the always-speaker toggle (Settings) and the per-call “…on mobile / …on speaker” phrase you used. |
| “Exact-alarm permission is off” | Grant it via the Alarms tab banner or Settings → Exact alarms. |
| Listener stops after reboot | Normal: restart the Shizuku server (see setup guide §2), then reopen Voico once. Also exempt Voico and Shizuku from battery optimisation. |
| Stock assistant/power menu also appears | Expected on some phones: the system still reacts to its own button. Choose a less contested key (e.g. a headset/voice-command key) in Settings if it bothers you. |

For developers/debugging: the overlay logs every hypothesis it hears
(`heard: …`, tag `VoicoOverlay`) and the key service logs its configuration
(`getevent -l … key=… mode=…`, tag `VoicoKeyService`) — both visible in
`adb logcat`.
