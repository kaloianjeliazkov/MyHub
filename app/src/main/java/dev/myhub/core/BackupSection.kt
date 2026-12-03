package dev.myhub.core

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.myhub.MyHubApp
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")
private fun Long.fmt() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).format(WHEN)

/** Settings → Backup & restore. */
@Composable
fun BackupSection() {
    val repo = MyHubApp.graph.backup
    val settings by repo.settings.collectAsStateWithLifecycle(BackupSettings())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<BackupFile, BackupSummary>?>(null) }

    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            message = runCatching { repo.writeTo(uri); "✓ Backup saved." }.getOrElse { "Couldn't save: ${it.message}" }
            busy = false
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { repo.readFrom(uri) }
                .onSuccess { f -> pending = f to repo.summarize(f) }
                .onFailure { message = it.message ?: "Couldn't read that file." }
            busy = false
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        tree ?: return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val name = runCatching {
                DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/').ifBlank { "chosen folder" }
            }.getOrDefault("chosen folder")
            runCatching { repo.setFolder(tree, name) }
                .onFailure { message = "That folder can't be used for automatic backups. Pick a folder on the phone (e.g. Documents)." }
                .onSuccess {
                    val r = repo.backupToFolder()
                    message = r.fold({ "✓ Automatic backups on. First one saved: $it" }, { "Folder set, but saving failed: ${it.message}" })
                }
            busy = false
        }
    }

    pending?.let { (file, s) ->
        val n = NumberFormat.getIntegerInstance()
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Restore this backup?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Made ${s.createdAt.fmt()}", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Text("• ${s.banks} bank connection${if (s.banks == 1) "" else "s"}")
                    Text("• ${n.format(s.transactions)} transactions" + (s.oldestTx?.let { " (from ${it.take(10)})" } ?: ""))
                    Text("• ${s.budgets} budget${if (s.budgets == 1) "" else "s"}")
                    Text("• ${s.cars} car${if (s.cars == 1) "" else "s"}, ${s.carDates} date${if (s.carDates == 1) "" else "s"}")
                    Text("• ${s.reminders} upcoming reminder${if (s.reminders == 1) "" else "s"}")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This replaces what's in MyHub now. Your private key stays as it is; " +
                            "if a bank asks, tap Reconnect in Settings → Banks.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null; busy = true
                    scope.launch {
                        message = runCatching { repo.restore(file); "✓ Restored." }.getOrElse { "Restore failed: ${it.message}" }
                        busy = false
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let {
            Card(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(16.dp)) }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Back up", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Saves banks, transaction history, names, categories, budgets, cars and reminders into one file. " +
                        "Banks only give the last 90 days again, so this is the only way to keep older history.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    settings.lastBackupAt?.let { "Last backup: ${it.fmt()}" } ?: "No backup yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { saveFile.launch(repo.fileName()) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Back up now…")
                }
                Text(
                    "Tip: choose Google Drive in the save screen to keep it off the phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Automatic weekly backup", style = MaterialTheme.typography.titleMedium)
                if (settings.folderUri == null) {
                    Text(
                        "Pick a folder once and MyHub saves a backup there every week, keeping the last ${BackupRepository.KEEP}.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("Choose folder…")
                    }
                } else {
                    Text("On · folder: ${settings.folderName ?: "chosen folder"}")
                    Text(
                        settings.lastAutoBackupAt?.let { "Last automatic backup: ${it.fmt()}" } ?: "Not run yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    settings.lastError?.let {
                        Text("Last attempt failed: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = {
                            busy = true
                            scope.launch {
                                message = repo.backupToFolder().fold({ "✓ Saved $it" }, { "Couldn't save: ${it.message}" })
                                busy = false
                            }
                        }, enabled = !busy) { Text("Save now") }
                        TextButton(onClick = { pickFolder.launch(null) }, enabled = !busy) { Text("Change") }
                        TextButton(onClick = { scope.launch { repo.setFolder(null, null); message = "Automatic backups off." } }, enabled = !busy) {
                            Text("Turn off", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Text(
                    "Google Drive doesn't allow apps to write to its folders automatically, so this uses a folder on the phone. " +
                        "It survives reinstalling MyHub, but not losing or resetting the phone — use “Back up now” to Drive now and then.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Restore", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Pick a MyHub backup file. You'll see what's in it before anything changes.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = { openFile.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
                    enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Restore from file…") }
            }
        }
    }
}
