package com.voico.app

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Main screen, structured as bottom tabs:
 *  - Home:     Shizuku status + key-listener toggle, next alarm summary
 *  - Alarms:   manage voice-set alarms (list, cancel one/all)
 *  - Contacts: saved spoken-name -> number rules
 *  - Settings: permissions, input device / trigger key / click duration,
 *              always-on-speaker toggle
 */
class MainActivity : ComponentActivity() {

    // The Shizuku binding lives in KeyListenerController (process lifetime),
    // so Activity recreation can never leak another keyservice process.

    // Bumped on resume / after permission results so the Compose UI re-reads
    // grants and Shizuku status.
    private var resumeTick by mutableIntStateOf(0)

    private val shizukuPermissionListener = object : Shizuku.OnRequestPermissionResultListener {
        override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
            if (requestCode == SHIZUKU_REQUEST_CODE) resumeTick++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyListenerController.init(this)
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {
        }

        val memory = ContactMemory(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                // resumeTick is read here so the whole screen recomposes on resume.
                @Suppress("UNUSED_EXPRESSION") resumeTick
                MainScreen(
                    memory = memory,
                    shizukuStatus = shizukuStatus(),
                    shizukuGranted = isShizukuGranted(),
                    shizukuRunning = isShizukuRunning(),
                    onRequestShizuku = { requestShizukuPermission() },
                    onOpenShizukuApp = { openShizukuApp() },
                    onListenerToggle = { enabled -> setListenerEnabled(enabled, memory) },
                    onRestartListener = {
                        KeyListenerController.stop()
                        KeyListenerController.start()
                    },
                    refreshSavedKey = resumeTick,
                    onChanged = { resumeTick++ }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
        // Restore the listener if the user left it on last time.
        val memory = ContactMemory(this)
        if (memory.listenerEnabled && isShizukuGranted() && !KeyListenerController.isRunning()) {
            KeyListenerController.start()
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------ Shizuku

    private fun isShizukuRunning(): Boolean = try {
        !Shizuku.isPreV11() && Shizuku.pingBinder()
    } catch (_: Exception) {
        false
    }

    private fun isShizukuGranted(): Boolean = isShizukuRunning() && try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    private fun shizukuStatus(): String = try {
        when {
            Shizuku.isPreV11() -> "Shizuku is too old — please update Shizuku."
            !Shizuku.pingBinder() -> "Shizuku is not running. Start it (ADB / wireless debugging / root), then reopen Voico."
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "Shizuku ready. The key listener can run with shell privileges."
            Shizuku.shouldShowRequestPermissionRationale() -> "Shizuku is running — permission was denied once. You can request it again."
            else -> "Shizuku is running — permission not granted yet. Tap “Request Shizuku permission”."
        }
    } catch (e: Exception) {
        "Shizuku unavailable: ${e.message}"
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.isPreV11()) {
                resumeTick++
                return
            }
            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
        } catch (e: Exception) {
            Log.w(TAG, "requestPermission failed", e)
        }
        resumeTick++
    }

    private fun openShizukuApp() {
        val intent = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?: packageManager.getLaunchIntentForPackage(SHIZUKU_PLUS_PACKAGE)
        if (intent != null) {
            startActivity(intent)
        } else {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun setListenerEnabled(enabled: Boolean, memory: ContactMemory) {
        memory.listenerEnabled = enabled
        if (enabled) KeyListenerController.start() else KeyListenerController.stop()
        resumeTick++
    }

    companion object {
        private const val TAG = "VoicoMain"
        private const val SHIZUKU_REQUEST_CODE = 1
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val SHIZUKU_PLUS_PACKAGE = "af.shizuku.plus.api"
    }
}

// ---------------------------------------------------------------------- UI

const val GITHUB_REPO_URL = "https://github.com/Jamsjz/voico"

private data class TabDef(val label: String, val glyph: String)

private val TABS = listOf(
    TabDef("Home", "H"),
    TabDef("Alarms", "A"),
    TabDef("Contacts", "C"),
    TabDef("Settings", "S")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    memory: ContactMemory,
    shizukuStatus: String,
    shizukuGranted: Boolean,
    shizukuRunning: Boolean,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onListenerToggle: (Boolean) -> Unit,
    onRestartListener: () -> Unit,
    refreshSavedKey: Int,
    onChanged: () -> Unit
) {
    val context = LocalContext.current

    var tab by rememberSaveable { mutableStateOf(0) }
    var listenerOn by remember { mutableStateOf(memory.listenerEnabled) }
    var alwaysSpeaker by remember { mutableStateOf(memory.alwaysSpeaker) }
    var triggerMode by remember { mutableIntStateOf(memory.triggerMode) }
    var longMs by remember { mutableStateOf(memory.longPressMs.toFloat()) }
    var requireAuth by remember { mutableStateOf(memory.requireAuthForCalls) }
    var devicePath by remember { mutableStateOf(memory.devicePath) }
    var keyCodeText by remember { mutableStateOf(memory.keyCode) }
    var durationMs by remember { mutableStateOf(memory.maxDurationMs.toFloat()) }
    var savedVersion by remember { mutableIntStateOf(0) }

    // Re-read persisted state after resume/permission changes.
    LaunchedEffect(refreshSavedKey) {
        listenerOn = memory.listenerEnabled
        devicePath = memory.devicePath
        keyCodeText = memory.keyCode
        triggerMode = memory.triggerMode
        longMs = memory.longPressMs.toFloat()
        requireAuth = memory.requireAuthForCalls
        alwaysSpeaker = memory.alwaysSpeaker
        savedVersion++
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { onChanged() }

    val canDrawOverlays = remember(refreshSavedKey) {
        Settings.canDrawOverlays(context)
    }

    val canExactAlarms = remember(refreshSavedKey) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(AlarmManager::class.java)
            am?.canScheduleExactAlarms() ?: false
        } else true
    }

    val alarmStore = remember(context) { AlarmStore(context) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Voico") }) },
        bottomBar = {
            NavigationBar {
                TABS.forEachIndexed { index, def ->
                    val selected = tab == index
                    NavigationBarItem(
                        selected = selected,
                        onClick = { tab = index },
                        icon = {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    def.glyph,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        },
                        label = { Text(def.label) }
                    )
                }
            }
        }
    ) { padding ->
        val tabModifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(16.dp)
            .verticalScroll(rememberScrollState())

        when (tab) {
        // ------------------------------------------------------------ HOME
            0 -> Column(
                modifier = tabModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Shizuku & key listener", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(shizukuStatus)
                        Spacer(Modifier.height(12.dp))
                        if (!shizukuGranted) {
                            Button(
                                onClick = onRequestShizuku,
                                enabled = shizukuRunning
                            ) { Text("Request Shizuku permission") }
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = onOpenShizukuApp) { Text("Open the Shizuku app") }
                            Spacer(Modifier.height(4.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = listenerOn,
                                enabled = shizukuGranted,
                                onCheckedChange = { enabled ->
                                    listenerOn = enabled
                                    memory.listenerEnabled = enabled
                                    onListenerToggle(enabled)
                                }
                            )
                            Text(
                                "  Listen for " +
                                    (if (memory.triggerMode == UserKeyService.MODE_LONG_PRESS) {
                                        "long press (${memory.keyCode}, ≥${memory.longPressMs}ms)"
                                    } else {
                                        "quick click (${memory.keyCode}, ≤${memory.maxDurationMs}ms)"
                                    }) +
                                    " on ${memory.devicePath}",
                                Modifier.padding(start = 8.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = requireAuth,
                                onCheckedChange = { enabled ->
                                    requireAuth = enabled
                                    memory.requireAuthForCalls = enabled
                                }
                            )
                            Column(Modifier.padding(start = 8.dp)) {
                                Text("Require fingerprint to call")
                                Text(
                                    BiometricHelper.statusText(context) +
                                        " · alarms never need it",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Trigger = selected key in the selected style (default: " +
                                "long-press KEY_POWER). Calls need fingerprint " +
                                "authentication when the toggle above is on; alarms do not.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Next alarm summary
                val alarms = remember(savedVersion, refreshSavedKey) { alarmStore.all() }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Next alarm", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        val next = alarms.firstOrNull()
                        if (next == null) {
                            Text(
                                "No alarms set. Quick-click the key and say “set an alarm for 5:30”.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                AlarmTimeParser.describe(
                                    next.triggerAtMillis, Calendar.getInstance()
                                ),
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                formatAlarmDate(next.triggerAtMillis),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { tab = 1 }) { Text("Manage alarms") }
                    }
                }

                // Support / star card
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Enjoying Voico?", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Voico is free and open source. Starring the project on GitHub " +
                                "helps other Android users discover it.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                try {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL))
                                    )
                                } catch (_: Exception) {
                                }
                            }
                        ) { Text("★ Star this project on GitHub") }
                    }
                }
            }

        // ---------------------------------------------------------- ALARMS
            1 -> Column(
                modifier = tabModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (!canExactAlarms) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Exact alarms are off", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Android needs this permission before voice-set alarms can fire on time.",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { openExactAlarmSettings(context) }) {
                                Text("Grant exact alarms")
                            }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Your alarms", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        val alarms = remember(savedVersion, refreshSavedKey) { alarmStore.all() }
                        if (alarms.isEmpty()) {
                            Text(
                                "No alarms set. Quick-click the key and say “set an alarm for 5:30”.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            alarms.forEach { alarm ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            AlarmTimeParser.describe(
                                                alarm.triggerAtMillis, Calendar.getInstance()
                                            ),
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            formatAlarmDate(alarm.triggerAtMillis),
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            AlarmScheduler.cancel(context, alarm.triggerAtMillis)
                                            alarmStore.remove(alarm.triggerAtMillis)
                                            savedVersion++
                                            onChanged()
                                        }
                                    ) { Text("Cancel") }
                                }
                            }
                            if (alarms.size > 1) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        alarms.forEach { alarm ->
                                            AlarmScheduler.cancel(context, alarm.triggerAtMillis)
                                            alarmStore.remove(alarm.triggerAtMillis)
                                        }
                                        savedVersion++
                                        onChanged()
                                    }
                                ) { Text("Cancel all alarms") }
                            }
                        }
                    }
                }

                Text(
                    "Say “set an alarm for 8:30” for the nearest morning/evening " +
                        "occurrence, “8:30 pm” to pin the evening, or “17:30” for " +
                        "24-hour time. Alarms reschedule themselves after a reboot.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

        // -------------------------------------------------------- CONTACTS
            2 -> Column(
                modifier = tabModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Saved contacts", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        val saved = remember(savedVersion, refreshSavedKey) { memory.all() }
                        if (saved.isEmpty()) {
                            Text(
                                "Nothing saved yet. The first time you say “call <name>” and pick " +
                                    "a number, Voico remembers it here and calls instantly next time.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            saved.forEach { contact ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "“${contact.spokenName}” → ${contact.displayName}",
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            contact.number,
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            memory.delete(contact.spokenName)
                                            savedVersion++
                                            onChanged()
                                        }
                                    ) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }

        // -------------------------------------------------------- SETTINGS
            else -> Column(
                modifier = tabModifier,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Permissions", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(8.dp))
                        PermissionRow(
                            label = "Read contacts (READ_CONTACTS)",
                            permission = Manifest.permission.READ_CONTACTS,
                            onGrant = {
                                permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                            }
                        )
                        PermissionRow(
                            label = "Call directly (CALL_PHONE)",
                            permission = Manifest.permission.CALL_PHONE,
                            onGrant = {
                                permissionLauncher.launch(Manifest.permission.CALL_PHONE)
                            }
                        )
                        PermissionRow(
                            label = "Microphone (RECORD_AUDIO)",
                            permission = Manifest.permission.RECORD_AUDIO,
                            onGrant = {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        )
                        PermissionRow(
                            label = "Phone state — speaker at answer (READ_PHONE_STATE)",
                            permission = Manifest.permission.READ_PHONE_STATE,
                            onGrant = {
                                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                            }
                        )
                        PermissionRow(
                            label = "Alarm notifications (POST_NOTIFICATIONS)",
                            permission = Manifest.permission.POST_NOTIFICATIONS,
                            onGrant = {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Draw over other apps (SYSTEM_ALERT_WINDOW)")
                            TextButton(
                                enabled = !canDrawOverlays,
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                }
                            ) { Text(if (canDrawOverlays) "Granted" else "Grant") }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Exact alarms (voice alarms)")
                            TextButton(
                                enabled = !canExactAlarms,
                                onClick = { openExactAlarmSettings(context) }
                            ) { Text(if (canExactAlarms) "Granted" else "Grant") }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Quick settings", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = devicePath,
                            onValueChange = { devicePath = it },
                            label = { Text("Input device path") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("Trigger key", fontWeight = FontWeight.Medium)
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            items(KEY_PRESETS) { (name, hex) ->
                                val selected = UserKeyService.normalizeKeyToken(keyCodeText) ==
                                    UserKeyService.normalizeKeyToken(hex)
                                OutlinedButton(onClick = {
                                    keyCodeText = hex
                                    // Suggested nodes where these keys live on
                                    // common devices; still freely editable.
                                    when (hex) {
                                        "0074" -> devicePath = "/dev/input/event1"
                                        "025d" -> devicePath = "/dev/input/event0"
                                    }
                                }) {
                                    Text(
                                        "$name · $hex",
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = keyCodeText,
                            onValueChange = { keyCodeText = it },
                            label = { Text("Custom key code") },
                            supportingText = {
                                Text("Hex as printed by getevent (025d), decimal (605), or name (KEY_ASSISTANT)")
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Text(
                            "The key must be supported by the input device above — " +
                                "check with: adb shell getevent -pl",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("Trigger style", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { triggerMode = UserKeyService.MODE_LONG_PRESS },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    "Long press",
                                    fontWeight = if (triggerMode == UserKeyService.MODE_LONG_PRESS) {
                                        FontWeight.Bold
                                    } else FontWeight.Normal
                                )
                            }
                            OutlinedButton(
                                onClick = { triggerMode = UserKeyService.MODE_QUICK_CLICK },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    "Quick click",
                                    fontWeight = if (triggerMode == UserKeyService.MODE_QUICK_CLICK) {
                                        FontWeight.Bold
                                    } else FontWeight.Normal
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        if (triggerMode == UserKeyService.MODE_LONG_PRESS) {
                            Text("Long-press trigger time: ${longMs.toInt()} ms (400–1200 ms)")
                            Slider(
                                value = longMs,
                                onValueChange = { longMs = it },
                                valueRange = 400f..1200f,
                                steps = 15
                            )
                        } else {
                            Text("Max quick-click duration: ${durationMs.toInt()} ms (300–400 ms)")
                            Slider(
                                value = durationMs,
                                onValueChange = { durationMs = it },
                                valueRange = 300f..400f,
                                steps = 9
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                memory.devicePath = devicePath.trim()
                                    .ifBlank { UserKeyService.DEFAULT_DEVICE }
                                memory.keyCode = keyCodeText.trim()
                                    .ifBlank { UserKeyService.DEFAULT_KEY_CODE }
                                memory.triggerMode = triggerMode
                                memory.longPressMs = longMs.toInt()
                                memory.maxDurationMs = durationMs.toInt()
                                if (listenerOn) onRestartListener()
                                onChanged()
                            }
                        ) { Text("Save settings") }
                        Text(
                            "Changes apply the next time the listener (re)starts.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = alwaysSpeaker,
                                onCheckedChange = { enabled ->
                                    alwaysSpeaker = enabled
                                    memory.alwaysSpeaker = enabled
                                }
                            )
                            Column(Modifier.padding(start = 8.dp)) {
                                Text("Always put calls on speaker")
                                Text(
                                    "Say “…on mobile” for a normal earpiece call, or " +
                                        "“…on speaker” to force speaker for one call.",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = requireAuth,
                                onCheckedChange = { enabled ->
                                    requireAuth = enabled
                                    memory.requireAuthForCalls = enabled
                                }
                            )
                            Column(Modifier.padding(start = 8.dp)) {
                                Text("Require fingerprint to call")
                                Text(
                                    "Listening starts instantly; a recognised call waits " +
                                        "for fingerprint success. Alarms never need it. " +
                                        BiometricHelper.statusText(context) + ".",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Text(
                    "Offline notes: speech uses Android's SpeechRecognizer with " +
                        "EXTRA_PREFER_OFFLINE — install FUTO Voice Input or Google's on-device " +
                        "speech pack for fully offline recognition. The getevent listener runs " +
                        "through Shizuku (shell user), so /dev/input/event0 needs no root in the app.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { }
    }
}

private fun openExactAlarmSettings(context: Context) {
    try {
        val intent = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:${context.packageName}")
        )
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}

private fun formatAlarmDate(triggerAtMillis: Long): String =
    SimpleDateFormat("EEE d MMM · h:mm a", Locale.getDefault()).format(Date(triggerAtMillis))

/** Preset trigger keys: display name to getevent hex code. Default is 025d. */
private val KEY_PRESETS: List<Pair<String, String>> = listOf(
    "KEY_POWER" to "0074",
    "KEY_ASSISTANT" to "025d",
    "KEY_VOLUMEUP" to "0073",
    "KEY_VOLUMEDOWN" to "0072",
    "KEY_CAMERA" to "00d4",
    "KEY_HOME" to "0066",
    "KEY_BACK" to "009e",
    "KEY_MENU" to "008b",
    "KEY_SEARCH" to "00d1",
    "KEY_VOICECOMMAND" to "00f2",
    "KEY_PLAYPAUSE" to "00a2",
    "KEY_WAKEUP" to "008f"
)

@Composable
private fun PermissionRow(
    label: String,
    permission: String,
    onGrant: () -> Unit
) {
    val context = LocalContext.current
    val granted = ContextCompat.checkSelfPermission(context, permission) ==
        PackageManager.PERMISSION_GRANTED
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label)
        TextButton(onClick = onGrant, enabled = !granted) {
            Text(if (granted) "Granted" else "Grant")
        }
    }
}
