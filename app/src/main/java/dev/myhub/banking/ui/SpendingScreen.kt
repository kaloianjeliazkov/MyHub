package dev.myhub.banking.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myhub.banking.Categorizer
import dev.myhub.banking.Category
import dev.myhub.banking.StoredTx
import dev.myhub.banking.formatMoney
import dev.myhub.banking.formatTime
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

fun Category.color(): Color = when (this) {
    Category.GROCERIES -> Color(0xFF2E9E5B)
    Category.CONVENIENCE -> Color(0xFF00695C)
    Category.RESTAURANTS -> Color(0xFFE07A2E)
    Category.DELIVERY -> Color(0xFFF2B233)
    Category.TRANSPORT -> Color(0xFF2F6FDB)
    Category.SHOPPING -> Color(0xFFC2408E)
    Category.BILLS -> Color(0xFF6B5BD6)
    Category.LOANS -> Color(0xFF34495E)
    Category.SUBSCRIPTIONS -> Color(0xFF8E44AD)
    Category.ENTERTAINMENT -> Color(0xFFD64545)
    Category.HEALTH -> Color(0xFF1AA6A6)
    Category.TRAVEL -> Color(0xFF3BA3E0)
    Category.CASH -> Color(0xFF7D8B2E)
    Category.FEES -> Color(0xFF8A6A4A)
    Category.PEOPLE -> Color(0xFFE0609A)
    Category.TRANSFERS -> Color(0xFF8C8C8C)
    Category.INCOME -> Color(0xFF2E9E5B)
    Category.OTHER -> Color(0xFF9E9E9E)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpendingScreen(onBack: () -> Unit, vm: SpendingViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var expanded by remember { mutableStateOf<Category?>(null) }
    var byShop by rememberSaveable { mutableStateOf(false) }
    var openShop by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<StoredTx?>(null) }
    var picking by remember { mutableStateOf(false) }
    var quickPick by remember { mutableStateOf<StoredTx?>(null) }

    quickPick?.let { tx ->
        CategoryPicker(
            tx = tx,
            onPick = { vm.setCategory(tx, it); quickPick = null },
            onDismiss = { quickPick = null },
        )
    }

    LaunchedEffect(vm.message) { vm.message?.let { snackbar.showSnackbar(it); vm.message = null } }

    selected?.let { tx ->
        TransactionDetails(
            tx = tx,
            ui = ui,
            onChangeCategory = { picking = true },
            onDismiss = { selected = null },
        )
        if (picking) {
            CategoryPicker(
                tx = tx,
                onPick = { vm.setCategory(tx, it); picking = false },
                onDismiss = { picking = false },
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spending") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = vm::refresh, enabled = !vm.busy && ui.connected) { Icon(Icons.Filled.Refresh, "Sync") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (vm.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }

            item { MonthSwitcher(ui.month, vm::prevMonth, vm::nextMonth) }

            if (ui.accountOptions.size > 1) item {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = ui.account == null, onClick = { vm.selectAccount(null) }, label = { Text("All accounts") })
                    ui.accountOptions.forEach { key ->
                        FilterChip(
                            selected = ui.account == key,
                            onClick = { vm.selectAccount(key) },
                            label = { Text(ui.accountLabels[key] ?: key.substringBefore('|')) },
                        )
                    }
                }
            }

            if (ui.currencies.size > 1) item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ui.currencies.forEach { c ->
                        FilterChip(selected = c == ui.currency, onClick = { vm.selectCurrency(c) }, label = { Text(c) })
                    }
                }
            }

            when {
                !ui.loaded -> item { Text("Loading…") }
                !ui.hasAnyTransactions -> item {
                    Text(
                        if (ui.connected) "No transactions yet. Tap ↻ to download them from your banks."
                        else "Connect a bank in Settings (⚙ on the home screen) first.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                else -> {
                    item { TotalsCard(ui) }
                    item {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = !byShop, onClick = { byShop = false },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            ) { Text("By category") }
                            SegmentedButton(
                                selected = byShop, onClick = { byShop = true },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            ) { Text("By shop") }
                        }
                    }
                    if (ui.rows.isEmpty()) item { Text("No spending in this month.", style = MaterialTheme.typography.bodyMedium) }
                    if (byShop) {
                        items(ui.shops, key = { "shop-" + it.key }) { shop ->
                            ShopBlock(
                                shop = shop,
                                ui = ui,
                                rank = ui.shops.indexOf(shop) + 1,
                                open = openShop == shop.key,
                                onToggle = { openShop = if (openShop == shop.key) null else shop.key },
                                onTxClick = { selected = it },
                            )
                        }
                    } else items(ui.rows, key = { "s-" + it.category.name }) { row ->
                        CategoryBlock(row, ui, expanded == row.category, showShare = true,
                            onToggle = { expanded = if (expanded == row.category) null else row.category },
                            onTxClick = { selected = it },
                            onMerchantClick = { quickPick = it })
                    }
                    if (ui.extraRows.isNotEmpty()) item {
                        Text("Not counted as spending", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                    }
                    items(ui.extraRows, key = { "x-" + it.category.name }) { row ->
                        CategoryBlock(row, ui, expanded == row.category, showShare = false,
                            onToggle = { expanded = if (expanded == row.category) null else row.category },
                            onTxClick = { selected = it },
                            onMerchantClick = { quickPick = it })
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                            Text("Count transfers between my accounts as spending", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Switch(checked = ui.countTransfers, onCheckedChange = vm::setCountTransfers)
                        }
                    }
                    item {
                        Text(
                            (ui.lastSync?.let { "Synced ${formatTime(it)}. " } ?: "") +
                                "Tap a transaction for details or to change its category (remembered for that merchant).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthSwitcher(month: YearMonth, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = onPrev) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous month") }
        Text(
            month.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())
                .replaceFirstChar { it.titlecase(Locale.getDefault()) } + " " + month.year,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onNext, enabled = month < YearMonth.now()) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next month")
        }
    }
}

@Composable
private fun TotalsCard(ui: SpendingUi) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Spent", style = MaterialTheme.typography.labelLarge)
            Text(formatMoney(ui.spent, ui.currency), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Income ${formatMoney(ui.income, ui.currency)}  ·  Net ${formatMoney(ui.income - ui.spent, ui.currency)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (ui.historyNotes.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("⚠ Incomplete month", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                ui.historyNotes.forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (ui.byAccount.size > 1) {
                Spacer(Modifier.height(10.dp))
                ui.byAccount.forEach { (key, amount) ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            ui.accountLabels[key] ?: key.substringBefore('|'),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(formatMoney(amount, ui.currency), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (ui.rows.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                // one stacked bar showing the split
                Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape)) {
                    ui.rows.forEach { r ->
                        if (r.share > 0f) Box(Modifier.weight(r.share).fillMaxHeight().background(r.category.color()))
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryBlock(
    row: CategoryRow,
    ui: SpendingUi,
    open: Boolean,
    showShare: Boolean,
    onToggle: () -> Unit,
    onTxClick: (StoredTx) -> Unit,
    onMerchantClick: (StoredTx) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(row.category.color()))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(row.category.label, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${row.txs.size} transaction${if (row.txs.size == 1) "" else "s"}" +
                            if (showShare) "  ·  ${(row.share * 100).toInt()}%" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(formatMoney(row.total.abs(), ui.currency), fontWeight = FontWeight.SemiBold)
            }
            if (showShare) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { row.share },
                    color = row.category.color(),
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                )
            }
        }
        if (open) {
            HorizontalDivider()
            if (row.category == Category.OTHER) {
                val clipboard = LocalClipboardManager.current
                TextButton(
                    onClick = {
                        // One line per merchant: name | description | MCC | bank code | count | total
                        val text = row.txs
                            .groupBy { Categorizer.merchantKey(it) }
                            .entries.sortedByDescending { it.value.size }
                            .joinToString("\n") { (_, list) ->
                                val t = list.first()
                                val total = list.sumOf { it.amount.toBigDecimal() }
                                listOf(
                                    Categorizer.merchantName(t).orEmpty(), t.description.orEmpty().take(60), t.mcc.orEmpty(),
                                    t.bankCode.orEmpty(), "${list.size}x", formatMoney(total, t.currency),
                                ).joinToString(" | ")
                            }
                        clipboard.setText(AnnotatedString("Uncategorised merchants:\n$text"))
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Copy merchant list (paste it to Claude)") }
            }
            if (row.category == Category.OTHER) {
                Text(
                    "Grouped by shop. Tap a shop to see its payments, or \"Set category\" to sort all of them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                row.txs.groupBy { Categorizer.merchantKey(it) }
                    .values.sortedByDescending { it.size }
                    .forEach { list -> MerchantRow(list, ui, onMerchantClick, onTxClick) }
            } else {
                row.txs.sortedByDescending { it.date }.forEach { tx -> TxRow(tx, ui, onTxClick) }
            }
        }
    }
}

@Composable
private fun MerchantRow(
    txs: List<StoredTx>,
    ui: SpendingUi,
    onSetCategory: (StoredTx) -> Unit,
    onTxClick: (StoredTx) -> Unit,
) {
    val first = txs.first()
    var open by remember(Categorizer.merchantKey(first)) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Categorizer.title(first), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(
                "${txs.size} payment${if (txs.size == 1) "" else "s"} · ${formatMoney(txs.sumOf { it.amount.toBigDecimal() }, first.currency)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { onSetCategory(first) }) { Text("Set category") }
    }
    if (open) {
        Column(Modifier.padding(start = 12.dp)) {
            txs.sortedByDescending { it.date }.forEach { tx -> TxRow(tx, ui, onTxClick) }
        }
    }
}

@Composable
private fun ShopBlock(
    shop: ShopRow,
    ui: SpendingUi,
    rank: Int,
    open: Boolean,
    onToggle: () -> Unit,
    onTxClick: (StoredTx) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$rank",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(28.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(shop.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(shop.category.color()))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${shop.category.label} · ${shop.txs.size}× · ${(shop.share * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(formatMoney(shop.total, ui.currency), fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { shop.share },
                color = shop.category.color(),
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            )
        }
        if (open) {
            HorizontalDivider()
            shop.txs.sortedByDescending { it.date }.forEach { tx -> TxRow(tx, ui, onTxClick) }
        }
    }
}

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM")

@Composable
private fun TxRow(tx: StoredTx, ui: SpendingUi, onClick: (StoredTx) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick(tx) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                Categorizer.title(tx),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val day = runCatching { LocalDate.parse(tx.date).format(DAY_FORMAT) }.getOrDefault(tx.date)
            Text(
                listOfNotNull(day, ui.accountLabels[tx.accountKey], if (tx.pending) "pending" else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(formatMoney(tx.amount, tx.currency))
    }
}

@Composable
private fun CategoryPicker(tx: StoredTx, onPick: (Category) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Category for ${Categorizer.title(tx)}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn {
                items(Category.entries.toList()) { cat ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(cat) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(cat.color()))
                        Spacer(Modifier.width(12.dp))
                        Text(cat.label)
                    }
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TransactionDetails(
    tx: StoredTx,
    ui: SpendingUi,
    onChangeCategory: () -> Unit,
    onDismiss: () -> Unit,
) {
    val category = ui.categories[tx.id] ?: Categorizer.categorize(tx, ui.overrides)
    val clipboard = LocalClipboardManager.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                formatMoney(tx.amount, tx.currency),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = if (tx.amount.startsWith("-")) MaterialTheme.colorScheme.onSurface else Color(0xFF2E9E5B),
            )
            Text(Categorizer.title(tx), style = MaterialTheme.typography.titleMedium)

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(category.color()))
                Spacer(Modifier.width(8.dp))
                Text(category.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                FilledTonalButton(onClick = onChangeCategory) { Text("Change category") }
            }
            HorizontalDivider()

            fun pretty(d: String?) = d?.let { runCatching { LocalDate.parse(it.take(10)).format(FULL_DAY) }.getOrDefault(it) }
            val status = when {
                tx.pending -> "Pending"
                tx.status == "BOOK" || tx.status == null -> "Booked"
                else -> tx.status
            }
            DetailRow("Date", pretty(tx.bookingDate ?: tx.date))
            DetailRow("Transaction date", pretty(tx.transactionDate)?.takeIf { tx.transactionDate != tx.bookingDate })
            DetailRow("Value date", pretty(tx.valueDate)?.takeIf { tx.valueDate != tx.bookingDate })
            DetailRow("Status", status)
            DetailRow("Account", ui.accountLabels[tx.accountKey] ?: tx.accountKey.substringBefore('|'))
            DetailRow(if (tx.amount.startsWith("-")) "Paid to" else "Received from", Categorizer.merchantName(tx))
            DetailRow(if (tx.amount.startsWith("-")) "Recipient account" else "Sender account", tx.counterpartyIban)
            DetailRow("Description", tx.description)
            DetailRow("Note", tx.note)
            DetailRow("Merchant category", tx.mcc?.let { "MCC $it" })
            DetailRow("Bank code", tx.bankCode)
            DetailRow("Reference", tx.reference)
            DetailRow("Transaction ID", tx.bankTxId)

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = {
                val text = listOfNotNull(
                    formatMoney(tx.amount, tx.currency), tx.counterparty, tx.description, tx.date, tx.reference,
                ).joinToString("\n")
                clipboard.setText(AnnotatedString(text))
            }) { Text("Copy details") }
        }
    }
}

private val FULL_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy")

@Composable
private fun DetailRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
