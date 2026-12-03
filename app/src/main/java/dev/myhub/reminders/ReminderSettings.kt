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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.myhub.MyHubApp
import dev.myhub.core.Notifier
import kotlinx.coroutines.launch
import java.time.LocalDateTime

data class AlarmPerms(val notify: Boolean, val fullScreen: Boolean, val battery: Boolean) {
    val allGood get() = notify && fullScreen && battery

    companion object {
        fun check(c: Context) = AlarmPerms(
            notify = Notifier.canNotify(c),
            fullScreen = Build.VERSION.SDK_INT < 34 || c.getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
            battery = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName),
        )
    }
}

/** Permission state that refreshes every time the screen comes back (e.g. from system settings). */
@Composable
fun rememberAlarmPerms(): Pair<AlarmPerms, () -> Unit> {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val perms = remember(tick) { AlarmPerms.check(context) }
    return perms to { tick++ }
}

/** "So alarms always ring" checklist; shows nothing when everything is allowed. */
@Composable
fun AlarmPermissionsCard(perms: AlarmPerms, onChanged: () -> Unit) {
    if (perms.allGood) return
    val context = LocalContext.current
    val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChanged() }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

/** Everything configurable about voice reminders / alarms. Lives in Settings → Reminders. */
@Composable
fun ReminderSettings() {
    val repo = MyHubApp.graph.reminders
    val state by repo.state.collectAsStateWithLifecycle(RemindersState())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val (perms, recheck) = rememberAlarmPerms()
    var note by remember { mutableStateOf<String?>(null) }

    val tonePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION")
        val uri: Uri? = res.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        val name = uri?.let { runCatching { RingtoneManager.getRingtone(context, it)?.getTitle(context) }.getOrNull() }
        val isDefault = uri == null || uri == Settings.System.DEFAULT_ALARM_ALERT_URI
        scope.launch { repo.setTone(if (isDefault) null else uri.toString(), if (isDefault) null else name) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AlarmPermissionsCard(perms, recheck)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        repo.schedule(
                            ParsedReminder(LocalDateTime.now().plusSeconds(5), "Test alarm"),
                            forceMyHub = true, exactMillis = System.currentTimeMillis() + 5_000,
                        )
                        note = "Rings in 5 seconds — try locking the phone."
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Test alarm (rings in 5 s)") }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Speech language")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Phone", "en-US" to "English", "bg-BG" to "Български").forEach { (code, name) ->
                        FilterChip(selected = state.voiceLang == code, onClick = { scope.launch { repo.setVoiceLang(code) } }, label = { Text(name) })
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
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
