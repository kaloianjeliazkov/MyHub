package dev.myhub.banking.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myhub.banking.Analytics
import dev.myhub.banking.formatMoney
import dev.myhub.core.Notifier
import java.math.BigDecimal

/** Green under 50%, yellow from 50%, orange from 80%, red from 100%. */
fun budgetColor(fraction: Float): Color = when {
    fraction >= 1f -> Color(0xFFD64545)
    fraction >= 0.8f -> Color(0xFFE88A2E)
    fraction >= 0.5f -> Color(0xFFE6B933)
    else -> Color(0xFF2E9E5B)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetsScreen(onBack: () -> Unit, vm: BudgetsViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<BudgetRow?>(null) }
    val context = LocalContext.current
    var canNotify by remember { mutableStateOf(Notifier.canNotify(context)) }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canNotify = it }

    editing?.let { row ->
        BudgetDialog(
            row = row,
            currency = ui.currency,
            onSave = { amount ->
                vm.setBudget(row.key, amount)
                editing = null
                if (amount != null && !canNotify && Build.VERSION.SDK_INT >= 33) {
                    askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onDismiss = { editing = null },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Budgets") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "${Analytics.monthName(ui.month)} · ${ui.daysLeft} days left. Tap a category to set its monthly limit. " +
                        "You'll get a notification at 50%, 80% and 100%.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (!canNotify && Build.VERSION.SDK_INT >= 33) item {
                OutlinedButton(onClick = { askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Allow budget notifications")
                }
            }
            if (!ui.loaded) item { Text("Loading…") }
            ui.total?.let { total -> item { BudgetCard(total, ui.currency, big = true) { editing = total } } }
            item { Text("Categories", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp)) }
            items(ui.rows, key = { it.key }) { row -> BudgetCard(row, ui.currency, big = false) { editing = row } }
        }
    }
}

@Composable
private fun BudgetCard(row: BudgetRow, currency: String, big: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (big) 16.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                row.category?.let {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(it.color()))
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    row.label,
                    style = if (big) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (row.limit != null) {
                    Text(
                        "${formatMoney(row.spent, currency)} / ${formatMoney(row.limit, currency)}",
                        fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    Text(formatMoney(row.spent, currency), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (row.limit != null) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { row.fraction.coerceIn(0f, 1f) },
                    color = budgetColor(row.fraction),
                    modifier = Modifier.fillMaxWidth().height(if (big) 10.dp else 6.dp).clip(CircleShape),
                )
                Spacer(Modifier.height(4.dp))
                val left = row.limit - row.spent
                Text(
                    when {
                        row.fraction >= 1f -> "Over by ${formatMoney(left.abs(), currency)} (${row.percent}%)"
                        row.fraction >= 0.8f -> "${row.percent}% used · ${formatMoney(left, currency)} left"
                        row.fraction >= 0.5f -> "${row.percent}% used · ${formatMoney(left, currency)} left"
                        else -> "${row.percent}% used · ${formatMoney(left, currency)} left"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.fraction >= 0.8f) budgetColor(row.fraction) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("No budget · tap to set one", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BudgetDialog(row: BudgetRow, currency: String, onSave: (BigDecimal?) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(row.limit?.stripTrailingZeros()?.toPlainString() ?: "") }
    val parsed = text.replace(',', '.').trim().toBigDecimalOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${row.label}: monthly budget") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { v -> text = v.filter { it.isDigit() || it == '.' || it == ',' }.take(9) },
                    singleLine = true,
                    label = { Text("Limit ($currency)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Spent this month: ${formatMoney(row.spent, currency)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(parsed) }, enabled = parsed != null && parsed.signum() > 0) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (row.limit != null) TextButton(onClick = { onSave(null) }) { Text("Remove") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
