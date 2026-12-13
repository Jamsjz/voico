# Installing Shizuku and setting up Voico

Voico needs [Shizuku](https://shizuku.rikka.app) for one job: reading hardware
button events (`/dev/input/event*`) as the privileged *shell* user, which a
normal app cannot do. Everything else (calling, alarms, speech) is plain
Android APIs. This guide walks through installing Shizuku, starting its
server, finding your button's **key name**, **key ID**, and **event node**,
and configuring Voico to match.

> **Requires:** Android 9 (API 28) or newer. Tested on an Infinix X6895B
> (Android 16); the steps below are generic Android.

---

## 1. Install Shizuku

1. Download Shizuku from its official site — <https://shizuku.rikka.app> —
   or from GitHub: <https://github.com/RikkaApps/Shizuku>. (Some phones also
   carry the Shizuku+ fork; the official app is recommended.)
2. Install the APK on your phone. Your browser/file manager will ask to
   allow installs from that source — allow it, then install.
3. Open the Shizuku app once so it can initialise.

## 2. Start the Shizuku server

Shizuku is an app *plus* a small server process. The server is what grants
privileges, and it must be (re)started after every reboot. Pick one method:

### Option A — Wireless debugging (Android 11+, no PC session needed after pairing)

1. On the phone: **Settings → System → Developer options → Wireless debugging**
   → turn it on (enable Developer options first via
   *Settings → About phone → tap “Build number” 7 times* if needed).
2. Tap **Pair device with pairing code**. Keep that screen open.
3. On a computer with `adb` (Android platform-tools) connected to the same
   network, run:

   ```bash
   adb pair <phone-ip>:<pairing-port>     # enter the 6-digit code shown
   adb connect <phone-ip>:<wifi-port>     # port shown on the Wireless debugging screen
   ```

4. Back on the phone, open the **Shizuku app** and tap
   **Start via wireless debugging**, then follow its prompts (it opens the
   Wireless debugging notification; tap the notification in Shizuku's
   notification to start the server).

Pairing only needs to be done once. After a reboot you only repeat step 4.

### Option B — USB debugging (computer connected)

1. On the phone: **Developer options → USB debugging** on, connect by USB,
   accept the debugging prompt on the phone.
2. Start the server from the computer:

   ```bash
   adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
   ```

   Path note: forks (e.g. Shizuku+) may use a different package folder —
   the Shizuku app's own start screen always shows the exact command for
   your copy; prefer that if it differs from the above.

### Option C — Root

If your phone is rooted, the Shizuku app offers a one-tap root start. Use it.

### Verify the server is running

```bash
adb shell ps -A | grep -i shizuku
```

You should see a `shizuku_server` (or `shizuku_plus_server`) process. In
Voico, the Home tab will say “Shizuku is running — permission not granted
yet” (next step) instead of “Shizuku is not running”.

> **Keep it alive:** exempt Shizuku *and* Voico from battery optimisation
> (**Settings → Apps → [app] → Battery → Unrestricted**), otherwise some
> OEM battery killers stop the listener in the background.

## 3. Find your button: key name, key ID, and event node

Voico's trigger is defined by three things:

| Setting in Voico | What it is | Example (assistant button) |
|---|---|---|
| **Trigger key → Custom key code** | the Linux input key code, as hex (`025d`), decimal (`605`), or symbolic name (`KEY_ASSISTANT`) | `025d` |
| **Input device path** | the event node that generates that key | `/dev/input/event0` |
| **Trigger style** | quick click (released within the limit) or long press (held ≥ threshold) | quick click |

The key *codes* are standard Linux codes and are the same on every Android
phone. The **event node numbers differ per phone** (and can even change
between boots), so always look yours up rather than copying numbers blindly.

### Step 1 — list devices and their keys

With USB/Wi-Fi debugging connected:

```bash
adb shell getevent -pl
```

You will see blocks like this (Infinix X6895B example):

```
add device 5: /dev/input/event0
  name:     "gpio-keys"
  events:
    KEY (0001): 025d

add device 4: /dev/input/event1
  name:     "mtk-pmic-keys"
  events:
    KEY (0001): KEY_POWER

add device 6: /dev/input/event2
  name:     "mtk-kpd"
  events:
    KEY (0001): KEY_VOLUMEDOWN        KEY_VOLUMEUP
```

So on this phone: assistant button = `event0` + `025d`, power button =
`event1` + `KEY_POWER` (`0074`), volume keys = `event2` + `0073`/`0072`.

### Step 2 — confirm by pressing the button

```bash
adb shell getevent -l /dev/input/event0   # substitute your candidate node
```

Press the physical button and watch for lines like:

```
/dev/input/event0: EV_KEY       025d  DOWN
/dev/input/event0: EV_KEY       025d  UP
```

The middle token is your **key ID** (hex); `DOWN`/`UP` bracket your press.

### Step 3 — common keys (name ↔ ID)

| Key | Symbolic name | Hex ID | Decimal |
|---|---|---|---|
| Assistant | `KEY_ASSISTANT` | `025d` | 605 |
| Power | `KEY_POWER` | `0074` | 116 |
| Volume up | `KEY_VOLUMEUP` | `0073` | 115 |
| Volume down | `KEY_VOLUMEDOWN` | `0072` | 114 |
| Camera | `KEY_CAMERA` | `00d4` | 212 |
| Home | `KEY_HOME` | `0066` | 102 |
| Back | `KEY_BACK` | `009e` | 158 |
| Menu | `KEY_MENU` | `008b` | 139 |
| Search | `KEY_SEARCH` | `00d1` | 209 |
| Voice command (headset) | `KEY_VOICECOMMAND` | `00f2` | 242 |
| Play/pause | `KEY_PLAYPAUSE` | `00a2` | 162 |
| Wakeup | `KEY_WAKEUP` | `008f` | 143 |

## 4. Configure Voico

1. Install the Voico APK (from the [GitHub release](../../) page or your own
   build) and open it.
2. **Home tab:** tap **Request Shizuku permission** and allow it. The status
   should turn into “Shizuku ready…”.
3. Turn on **Listen for …** (the main toggle).
4. **Settings tab → Permissions:** grant **Contacts**, **Call directly**,
   **Microphone** (required for calls), **Phone state** (lets speaker routing
   apply the moment a call is answered), **Alarm notifications**, **Exact
   alarms → Grant** (opens the system “Alarms & reminders” screen; needed
   for voice-set alarms to fire on time), and **Draw over other apps** if
   your Android version asks for it.
5. **Settings → Quick settings:**
   - tap a **Trigger key** preset chip, *or* type a custom code;
   - set the **Input device path** to the node from §3 (the `KEY_POWER`
     preset suggests `/dev/input/event1`, `KEY_ASSISTANT` suggests
     `/dev/input/event0` — always confirm with `getevent -pl` on *your*
     phone);
   - choose **Long press** (default, 900 ms) or **Quick click** (≤350 ms)
     and adjust the slider;
   - flip **Always put calls on speaker** if wanted, and
     **Require fingerprint to call** (see the user guide);
   - tap **Save settings** — this persists everything and restarts the
     listener with the new values.
6. **Verify:** lock the phone and use the trigger. The overlay should wake
   the screen and start listening immediately. If nothing happens, work
   through the [troubleshooting table](user-guide.md#troubleshooting).

Defaults for a fresh install: **long-press `KEY_POWER` (`0074`)** — on many
phones the power-key node is `/dev/input/event1` (Voico suggests it when no
device path has been saved yet), long-press threshold **900 ms**,
fingerprint-for-calls **on**, always-speaker **off**.
