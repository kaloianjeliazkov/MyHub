package dev.myhub.reminders

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Settings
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
fun RemindersScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val repo = MyHubApp.graph.reminders
    val state by repo.state.collectAsStateWithLifecycle(RemindersState())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    var typed by remember { mutableStateOf("") }
    val parsed = remember(typed) { ReminderParser.parse(typed, LocalDateTime.now()) }
    var lastSet by remember { mutableStateOf<String?>(null) }
    val (perms, recheck) = rememberAlarmPerms()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reminders") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Reminder settings") } },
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
            if (!perms.allGood) item { AlarmPermissionsCard(perms, recheck) }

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
                                    lastSet = "✓ " + describe(p) + if (how == SetResult.CLOCK_ALARM) " (Clock app)" else ""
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
                            if (r.inClock) Text(
                                "In your Clock app — delete it there to cancel",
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
        }
    }
}
