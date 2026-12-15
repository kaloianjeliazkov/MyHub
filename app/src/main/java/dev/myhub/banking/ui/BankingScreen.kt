package dev.myhub.banking.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import dev.myhub.reminders.ReminderSettings
import dev.myhub.reminders.RemindersList
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myhub.banking.BankingState
import dev.myhub.banking.Connection
import dev.myhub.banking.Preconfig
import dev.myhub.banking.formatMoney
import dev.myhub.banking.formatTime
import kotlinx.coroutines.flow.MutableStateFlow

/** Settings sub-pages. */
enum class SettingsPage(val title: String) { BANKS("Banks"), WIDGET("Balance widget"), REMINDERS("Reminders & alarms"), BACKUP("Backup & restore"), SETUP("Enable Banking setup") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BankingScreen(
    callbackFlow: MutableStateFlow<String?>,
    onBack: () -> Unit,
    initialPage: String? = null,
    vm: BankingViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val callback by callbackFlow.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val openedDirectly = initialPage != null
    var page by rememberSaveable {
        mutableStateOf(initialPage?.let { p -> SettingsPage.entries.firstOrNull { it.name.equals(p, true) } })
    }
    // First-time setup: nothing configured yet → go straight to the setup page
    LaunchedEffect(state.appId.isBlank(), vm.hasKey) {
        if (page == null && (state.appId.isBlank() || !vm.hasKey) && state.connections.isEmpty()) page = SettingsPage.SETUP
    }
    fun back() { if (page != null && !openedDirectly) page = null else onBack() }
    BackHandler(enabled = page != null && !openedDirectly) { page = null }

    // Deep link from the bank redirect (only used with a custom-scheme redirect URL)
    LaunchedEffect(callback) {
        callback?.let {
            page = SettingsPage.BANKS
            vm.completeAuth(it)
            callbackFlow.value = null
        }
    }
    LaunchedEffect(vm.message) {
        vm.message?.let { snackbar.showSnackbar(it); vm.message = null }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page?.title ?: "Settings") },
                navigationIcon = {
                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (state.isConnected && (page == SettingsPage.BANKS || page == SettingsPage.WIDGET)) {
                        IconButton(onClick = vm::refresh, enabled = !vm.busy) { Icon(Icons.Filled.Refresh, "Refresh") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        vm.authUrl?.let { url ->
            BankLoginDialog(
                url = url,
                redirectPrefix = state.redirectUrl,
                onCallback = { vm.completeAuth(it) },
                onDismiss = { vm.authUrl = null },
            )
        }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (vm.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }

            when (page) {
                null -> item { SettingsMenu(state, vm.hasKey) { page = it } }

                SettingsPage.BANKS -> {
                    // Temporary problems (network drop, bank hiccup): just a note — it clears on the next good refresh.
                    state.lastError?.takeIf { state.connections.none { it.lastError != null } }?.let { msg ->
                        item {
                            Text(
                                "Last refresh: $msg",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(state.connections, key = { it.sessionId }) { conn -> ConnectionCard(conn, state, vm) }
                    if (state.appId.isNotBlank() && vm.hasKey) {
                        item { ConnectCard(state, vm) }
                        items(vm.banks, key = { it.name + it.country }) { bank ->
                            ListItem(
                                headlineContent = { Text(bank.name) },
                                supportingContent = { Text(bank.country) },
                                modifier = Modifier.clickable(enabled = !vm.busy) { vm.connect(bank) },
                            )
                        }
                        if (state.pendingAuthState != null) item { PasteCallbackCard(vm) }
                    } else item {
                        Text("Finish “Enable Banking setup” first.", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                SettingsPage.WIDGET -> item {
                    if (state.isConnected) WidgetCard(state, vm)
                    else Text("Connect a bank first.", style = MaterialTheme.typography.bodyMedium)
                }

                SettingsPage.REMINDERS -> {
                    item { RemindersList() }
                    item { ReminderSettings() }
                }

                SettingsPage.BACKUP -> item { dev.myhub.core.BackupSection() }

                SettingsPage.SETUP -> item { SettingsCard(state, vm) }
            }
        }
    }
}

@Composable
private fun SettingsMenu(state: BankingState, hasKey: Boolean, open: (SettingsPage) -> Unit) {
    val reminders by dev.myhub.MyHubApp.graph.reminders.state
        .collectAsStateWithLifecycle(dev.myhub.reminders.RemindersState())
    Card(Modifier.fillMaxWidth()) {
        Column {
            MenuRow(Icons.Outlined.AccountBalance, "Banks",
                state.connections.joinToString(", ") { it.bankName }.ifBlank { "Connect UBB, Revolut…" }) { open(SettingsPage.BANKS) }
            HorizontalDivider()
            MenuRow(Icons.Outlined.Widgets, "Balance widget",
                state.lastUpdated?.let { "Accounts, names · refreshed ${formatTime(it)}" } ?: "Accounts and names on the widget") { open(SettingsPage.WIDGET) }
            HorizontalDivider()
            val upcoming = reminders.items.count { it.atMillis > System.currentTimeMillis() }
            MenuRow(Icons.Outlined.Alarm, "Reminders & alarms",
                (if (upcoming > 0) "$upcoming upcoming · " else "Speak or type a reminder · ") + "sound: ${reminders.toneName ?: "default"}") { open(SettingsPage.REMINDERS) }
            HorizontalDivider()
            val backup by dev.myhub.MyHubApp.graph.backup.settings.collectAsStateWithLifecycle(dev.myhub.core.BackupSettings())
            MenuRow(Icons.Outlined.Backup, "Backup & restore",
                (backup.lastBackupAt?.let { "Last backup ${formatTime(it)}" } ?: "No backup yet") +
                    if (backup.folderUri != null) " · weekly auto" else "") { open(SettingsPage.BACKUP) }
            HorizontalDivider()
            MenuRow(Icons.Outlined.Key, "Enable Banking setup",
                if (state.appId.isNotBlank() && hasKey) "App ID and key ✓" else "Needs setup") { open(SettingsPage.SETUP) }
        }
    }
}

@Composable
private fun MenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        leadingContent = { Icon(icon, null) },
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun ConnectionCard(conn: Connection, state: BankingState, vm: BankingViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(conn.bankName, style = MaterialTheme.typography.titleLarge)
            conn.validUntil?.let { Text("Access valid until ${it.take(10)}", style = MaterialTheme.typography.bodySmall) }
            conn.lastError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(onClick = { vm.reconnect(conn) }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Reconnect ${conn.bankName}")
                }
            }
            conn.accounts.forEach { acc ->
                val bal = state.balances.firstOrNull { it.uid == acc.uid }
                val nick = state.accountNicknames[acc.key]
                var renaming by remember { mutableStateOf(false) }
                if (renaming) {
                    RenameDialog(
                        current = nick ?: "",
                        placeholder = acc.name,
                        onSave = { vm.rename(acc.key, it); renaming = false },
                        onDismiss = { renaming = false },
                    )
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(nick ?: acc.name)
                        Text(
                            listOfNotNull(if (nick != null) acc.name else null, acc.iban?.let { "…" + it.takeLast(4) }).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(bal?.let { formatMoney(it.amount, it.currency) } ?: "—", fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, "Rename ${acc.name}") }
                }
            }
            TextButton(onClick = { vm.disconnect(conn.sessionId) }, enabled = !vm.busy) { Text("Disconnect ${conn.bankName}") }
        }
    }
}

@Composable
private fun WidgetCard(state: BankingState, vm: BankingViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            state.lastUpdated?.let { Text("Last refreshed ${formatTime(it)}", style = MaterialTheme.typography.bodySmall) }
            Text(
                "Tick what the widget shows. Flip between them with ‹ › (or tap the amount). " +
                    "Rename accounts with ✎ above.",
                style = MaterialTheme.typography.bodySmall,
            )
            WidgetCheckRow(
                checked = state.widgetShowTotal,
                title = "Total of ticked accounts",
                onChange = vm::setWidgetShowTotal,
            )
            state.allAccounts.forEach { acc ->
                WidgetCheckRow(
                    checked = acc.key !in state.widgetHiddenKeys,
                    title = state.displayName(acc),
                    onChange = { vm.setOnWidget(acc.key, it) },
                )
            }
            if (state.widgetAccounts.isEmpty()) {
                Text("Nothing ticked: the widget will show the total.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hide amounts on home screen", Modifier.weight(1f))
                Switch(checked = state.hideAmountsInWidget, onCheckedChange = vm::setHideAmounts)
            }
            Text(
                "Add it: long-press the home screen → Widgets → MyHub → Bank balance.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun WidgetCheckRow(checked: Boolean, title: String, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(title, Modifier.weight(1f))
    }
}

@Composable
private fun ConnectCard(state: BankingState, vm: BankingViewModel) {
    val connected = state.connections.map { it.bankName.lowercase() }
    val quick = Preconfig.QUICK_BANKS.filter { qb -> connected.none { it.contains(qb.match.lowercase()) } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (state.isConnected) "Add another bank" else "Connect your bank", style = MaterialTheme.typography.titleMedium)
            Text(
                "Log in and approve in your bank's app. You'll come straight back here.",
                style = MaterialTheme.typography.bodySmall,
            )
            quick.forEach { qb ->
                Button(onClick = { vm.connectQuick(qb) }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Connect ${qb.label}")
                }
            }
            TextButton(onClick = { vm.loadBanks(state.country) }, enabled = !vm.busy) { Text("A different bank…") }
        }
    }
}

@Composable
private fun SettingsCard(state: BankingState, vm: BankingViewModel) {
    var appId by remember(state.appId) { mutableStateOf(state.appId) }
    var redirect by remember(state.redirectUrl) { mutableStateOf(state.redirectUrl) }
    var country by remember(state.country) { mutableStateOf(state.country) }
    val context = LocalContext.current

    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val pem = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        if (pem != null) vm.importKey(pem)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {

            OutlinedTextField(
                value = appId, onValueChange = { appId = it },
                label = { Text("Application ID") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = redirect, onValueChange = { redirect = it },
                label = { Text("Redirect URL (must be whitelisted in your app)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = country, onValueChange = { country = it.take(2) },
                label = { Text("Country (ISO code, e.g. BG)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveSettings(appId, redirect, country) }, enabled = !vm.busy) { Text("Save") }
                OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }, enabled = !vm.busy) {
                    Text(if (vm.hasKey) "Replace private key" else "Import private key (.pem)")
                }
            }
            Text(
                if (vm.hasKey) "✓ Private key stored (encrypted with Android Keystore)" else "No private key yet",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PasteCallbackCard(vm: BankingViewModel) {
    var url by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ended up in a browser?", style = MaterialTheme.typography.titleSmall)
            Text(
                "If the bank finished in a browser on a \"localhost can't be reached\" page, copy that page's " +
                    "full address and paste it here.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = url, onValueChange = { url = it },
                label = { Text("…?code=…&state=…") }, modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.completeAuth(url) }, enabled = url.contains("code=") && !vm.busy) { Text("Finish connecting") }
        }
    }
}

@Composable
private fun RenameDialog(current: String, placeholder: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename account") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(30) },
                    singleLine = true,
                    label = { Text("Name on widget") },
                    placeholder = { Text(placeholder) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Leave empty to use the bank's name.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
