package dev.myhub.reminders

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import dev.myhub.MyHubApp
import dev.myhub.core.Notifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Opened from the mic widget: listens, understands "remind me at 7 to call mom",
 * shows what it understood for 3 seconds (editable), then sets the alarm and closes.
 */
class VoiceReminderActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = MyHubApp.graph.reminders
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var heard by rememberSaveable { mutableStateOf<String?>(null) }
                var listening by remember { mutableStateOf(false) }
                var lang by remember { mutableStateOf<String?>(null) }
                var noSpeech by remember { mutableStateOf(false) }
                var done by remember { mutableStateOf<String?>(null) }

                val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
                    listening = false
                    val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                    if (text == null) { if (heard == null) finish() } else heard = text
                }
                val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

                fun listen() {
                    val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PROMPT, if (lang == "bg-BG") "Напр. „напомни ми в 7 да звънна на мама“" else "e.g. “remind me at 7 to call mom”")
                    lang?.let { i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
                    try { listening = true; speech.launch(i) } catch (_: ActivityNotFoundException) {
                        listening = false; noSpeech = true; if (heard == null) heard = ""
                    }
                }

                LaunchedEffect(Unit) {
                    lang = repo.current().voiceLang
                    if (heard == null) listen()
                }

                done?.let { msg ->
                    LaunchedEffect(msg) { delay(1400); finish() }
                    AlertDialog(onDismissRequest = { finish() }, confirmButton = {}, title = { Text("✓ Set") }, text = { Text(msg) })
                    return@MaterialTheme
                }

                val text = heard ?: return@MaterialTheme
                if (listening) return@MaterialTheme
                ConfirmDialog(
                    initial = text,
                    noSpeech = noSpeech,
                    lang = lang,
                    onLang = { l -> lang = l; lifecycleScope.launch { repo.setVoiceLang(l) }; listen() },
                    onAgain = { listen() },
                    onCancel = { finish() },
                    onSet = { p ->
                        if (Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(this@VoiceReminderActivity)) {
                            notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        lifecycleScope.launch {
                            val how = repo.schedule(p)
                            done = describe(p) + if (how == SetResult.CLOCK_ALARM) "\nAlarm added to your Clock app." else "\nMyHub will notify you."
                        }
                    },
                )
            }
        }
    }
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM")

fun describe(p: ParsedReminder): String {
    val d = p.at.toLocalDate()
    val day = when (d) {
        LocalDate.now() -> "Today"
        LocalDate.now().plusDays(1) -> "Tomorrow"
        else -> p.at.format(DAY)
    }
    return "$day ${p.at.format(TIME)}" + if (p.label.isNotBlank()) " · ${p.label}" else ""
}

@Composable
private fun ConfirmDialog(
    initial: String,
    noSpeech: Boolean,
    lang: String?,
    onLang: (String?) -> Unit,
    onAgain: () -> Unit,
    onCancel: () -> Unit,
    onSet: (ParsedReminder) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    var touched by remember(initial) { mutableStateOf(noSpeech) }
    val parsed = remember(text) { ReminderParser.parse(text, LocalDateTime.now()) }
    var countdown by remember(initial) { mutableIntStateOf(3) }

    // Understood it straight away and the user didn't touch anything → set it automatically.
    if (parsed != null && !touched) {
        LaunchedEffect(initial) {
            while (countdown > 0) { delay(1000); countdown-- }
            onSet(parsed)
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (parsed != null) describe(parsed) else "I didn't catch a time") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; touched = true },
                    label = { Text(if (noSpeech) "Type it (speech isn't available)" else "What I heard (you can edit)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (parsed == null) {
                    Text(
                        "Say a time, e.g. “at 7:30”, “tomorrow at 8”, “in 20 minutes”, „в 7 вечерта“, „след 10 минути“.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (!touched) {
                    Text("Setting in $countdown…", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Phone", "en-US" to "English", "bg-BG" to "Български").forEach { (code, name) ->
                        FilterChip(selected = lang == code, onClick = { touched = true; onLang(code) }, label = { Text(name) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onSet) }, enabled = parsed != null) { Text("Set") }
        },
        dismissButton = {
            Row {
                if (!noSpeech) TextButton(onClick = { touched = true; onAgain() }) { Text("🎤 Again") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        },
    )
}
