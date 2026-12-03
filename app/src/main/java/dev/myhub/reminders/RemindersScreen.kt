package dev.myhub.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import dev.myhub.core.Notifier
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.myhub.MyHubApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersScreen(onBack: () -> Unit) {
    val repo = MyHubApp.graph.reminders
    val state by repo.state.collectAsStateWithLifecycle(RemindersState())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    var typed by remember { mutableStateOf("") }
    val parsed = remember(typed) { ReminderParser.parse(typed, LocalDateTime.now()) }
    var lastSet by remember { mutableStateOf<String?>(null) }
    val tonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION")
        val uri: Uri? = res.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        val name = uri?.let { runCatching { RingtoneManager.getRingtone(context, it)?.getTitle(context) }.getOrNull() }
        val isDefault = uri == null || uri == Settings.System.DEFAULT_ALARM_ALERT_URI
        scope.launch { repo.setTone(if (isDefault) null else uri.toString(), if (isDefault) null else name) }
    }
    var permTick by remember { mutableIntStateOf(0) }
    val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permTick++ }
    // Re-check permissions whenever we come back to this screen
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) permTick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val perms = remember(permTick) { Perms.check(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reminders") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { context.startActivity(Intent(context, VoiceReminderActivity::class.java)) },
                icon = { Icon(Icons.Filled.Mic, null) },
                text = { Text("Speak") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!perms.fullScreen || !perms.notify || !perms.battery) item {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("So alarms always ring:", style = MaterialTheme.typography.titleSmall)
                        if (!perms.notify) TextButton(onClick = {
                            if (Build.VERSION.SDK_INT >= 33) notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }) { Text("• Allow notifications") }
                        if (!perms.fullScreen) TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + context.packageName)))
                            }
                        }) { Text("• Allow full-screen alarms (lock screen)") }
                        if (!perms.battery) TextButton(onClick = {
                            runCatching {
                                @SuppressLint("BatteryLife")
                                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
                                context.startActivity(i)
                            }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
                        }) { Text("• Don't let battery saver delay alarms") }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = typed, onValueChange = { typed = it; lastSet = null },
                            label = { Text("Or type: “gym tomorrow at 7”") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                lastSet ?: parsed?.let { describe(it) } ?: if (typed.isBlank()) "" else "No time found yet",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = {
                                val p = parsed ?: return@Button
                                scope.launch {
                                    val how = repo.schedule(p)
                                    lastSet = "✓ " + describe(p) + if (how == SetResult.CLOCK_ALARM) " (Clock app)" else " (MyHub alarm)"
                                    typed = ""
                                }
                            }, enabled = parsed != null) { Text("Set") }
                        }
                    }
                }
            }

            val upcoming = state.items.filter { it.atMillis > now - 60_000 }
            item { Text("Upcoming", style = MaterialTheme.typography.titleMedium) }
            if (upcoming.isEmpty()) item {
                Text(
                    "Nothing yet. Tip: add the “Voice reminder” widget to your home screen, tap it and say " +
                        "“remind me at 7 to call mom” or „събуди ме утре в 6 и половина“.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(upcoming, key = { it.id }) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(describe(ParsedReminder(r.at, r.label)))
                            Text(
                                if (r.inClock) "Alarm in your Clock app — delete it there to cancel" else "MyHub alarm",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { scope.launch { repo.delete(r) } }) {
                            Icon(Icons.Outlined.Delete, if (r.inClock) "Remove from list" else "Cancel reminder")
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Settings", style = MaterialTheme.typography.titleMedium)
                    Text("Speech language", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Phone", "en-US" to "English", "bg-BG" to "Български").forEach { (code, name) ->
                            FilterChip(selected = state.voiceLang == code, onClick = { scope.launch { repo.setVoiceLang(code) } }, label = { Text(name) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Alarm sound")
                            Text(state.toneName ?: "Phone's default alarm", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = {
                            tonePicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_RINGTONE)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, state.toneUri?.let(Uri::parse)))
                        }) { Text("Change") }
                    }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val ms = System.currentTimeMillis() + 5_000
                            repo.schedule(ParsedReminder(LocalDateTime.now().plusSeconds(5), "Test alarm"), forceMyHub = true, exactMillis = ms)
                            lastSet = "Test alarm rings in 5 seconds — try locking the phone"
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Test alarm (rings in 5 s)") }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Use the Clock app instead")
                            Text(
                                "Off: MyHub rings itself. On: alarms within 24 h go into your Clock app; later dates still ring in MyHub.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = state.useClockApp, onCheckedChange = { v -> scope.launch { repo.setUseClockApp(v) } })
                    }
                }
            }
        }
    }
}

private data class Perms(val notify: Boolean, val fullScreen: Boolean, val battery: Boolean) {
    companion object {
        fun check(c: Context) = Perms(
            notify = Notifier.canNotify(c),
            fullScreen = Build.VERSION.SDK_INT < 34 || c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
            battery = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName),
        )
    }
}
