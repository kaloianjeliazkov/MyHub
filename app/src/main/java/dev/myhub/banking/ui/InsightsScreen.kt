package dev.myhub.banking.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myhub.banking.Analytics
import dev.myhub.banking.Categorizer
import dev.myhub.banking.Category
import dev.myhub.banking.formatMoney
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val INCOME_GREEN = Color(0xFF2E9E5B)
private val SPEND_RED = Color(0xFFD64545)
private val OTHER_GREY = Color(0xFFB0B0B0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(onBack: () -> Unit, vm: InsightsViewModel = viewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Insights") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!ui.loaded) {
                item { Text("Loading…") }
                return@LazyColumn
            }
            if (ui.months.isEmpty()) {
                item { Text("No transactions yet. Connect a bank and sync in Spending first.") }
                return@LazyColumn
            }

            // ---- Smart observations
            if (ui.insights.isNotEmpty()) {
                item { SectionTitle("What stands out") }
                items(ui.insights) { InsightCard(it) }
            }

            // ---- Range
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("History", Modifier.weight(1f))
                    listOf(6, 12).forEach { n ->
                        FilterChip(selected = ui.rangeMonths == n, onClick = { vm.setRange(n) }, label = { Text("$n months") })
                    }
                }
            }

            // ---- Monthly spending, stacked by category
            item {
                ChartCard("Spending per month", note = "Faded bars: month in progress or only partly downloaded.") {
                    val colors = ui.chartCategories.associateWith { it.color() }
                    StackedBarChart(
                        labels = ui.months.map { InsightsViewModel.shortMonth(it.month) },
                        stacks = ui.months.map { mb ->
                            val top = ui.chartCategories.map { c -> colors.getValue(c) to (mb.byCategory[c]?.toFloat() ?: 0f) }
                            val rest = mb.byCategory.filterKeys { it !in ui.chartCategories }.values
                                .fold(BigDecimal.ZERO) { a, b -> a + b }.toFloat()
                            top + (OTHER_GREY to rest)
                        },
                        faded = ui.months.map { it.partial },
                    )
                    Spacer(Modifier.height(8.dp))
                    Legend(ui.chartCategories.map { it.label to it.color() } + ("Everything else" to OTHER_GREY))
                    Spacer(Modifier.height(8.dp))
                    ui.months.reversed().take(3).forEach { mb ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(Analytics.monthName(mb.month), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(formatMoney(mb.spent, ui.currency), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // ---- Income vs expenses
            item {
                ChartCard("Income vs expenses") {
                    GroupedBarChart(
                        labels = ui.months.map { InsightsViewModel.shortMonth(it.month) },
                        a = ui.months.map { it.income.toFloat() },
                        b = ui.months.map { it.spent.toFloat() },
                        colorA = INCOME_GREEN,
                        colorB = SPEND_RED,
                    )
                    Spacer(Modifier.height(8.dp))
                    Legend(listOf("Income" to INCOME_GREEN, "Expenses" to SPEND_RED))
                    Spacer(Modifier.height(8.dp))
                    ui.months.reversed().forEach { mb ->
                        val net = mb.income - mb.spent
                        Row(Modifier.fillMaxWidth()) {
                            Text(Analytics.monthName(mb.month) + if (mb.partial) " *" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(
                                (if (net.signum() >= 0) "+" else "") + formatMoney(net, ui.currency),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (net.signum() >= 0) INCOME_GREEN else SPEND_RED,
                            )
                        }
                    }
                    Text("* in progress or partly downloaded", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // ---- Years
            if (ui.years.isNotEmpty()) item {
                ChartCard("By year") {
                    ui.years.forEach { (year, spent, income) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("$year", Modifier.width(56.dp), fontWeight = FontWeight.SemiBold)
                            Column(Modifier.weight(1f)) {
                                Text("Spent ${formatMoney(spent, ui.currency)}", style = MaterialTheme.typography.bodySmall)
                                Text("Income ${formatMoney(income, ui.currency)}", style = MaterialTheme.typography.bodySmall)
                            }
                            val net = income - spent
                            Text(
                                (if (net.signum() >= 0) "+" else "") + formatMoney(net, ui.currency),
                                color = if (net.signum() >= 0) INCOME_GREEN else SPEND_RED,
                            )
                        }
                    }
                    Text("Only covers what's been downloaded.", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // ---- Category breakdown for the range
            item {
                ChartCard("Where it went (last ${ui.months.size} months)") {
                    Row(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape)) {
                        ui.breakdown.forEach { (cat, v) ->
                            val w = if (ui.breakdownTotal.signum() == 0) 0f else v.toFloat() / ui.breakdownTotal.toFloat()
                            if (w > 0f) Box(Modifier.weight(w).fillMaxHeight().background(cat.color()))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    ui.breakdown.forEach { (cat, v) ->
                        val pct = if (ui.breakdownTotal.signum() == 0) 0
                        else v.multiply(BigDecimal(100)).divide(ui.breakdownTotal, 0, RoundingMode.HALF_UP).toInt()
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(cat.color()))
                            Spacer(Modifier.width(8.dp))
                            Text(cat.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text("$pct%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(44.dp))
                            Text(formatMoney(v, ui.currency), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            // ---- Trends
            if (ui.trends.isNotEmpty()) item {
                ChartCard("Trends", note = "This month's pace vs your average of the previous 3 months.") {
                    ui.trends.forEach { t ->
                        val up = t.percent > 0
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(t.category.color()))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.category.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "On pace for ${formatMoney(t.pace, ui.currency)} · usually ${formatMoney(t.average, ui.currency)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                (if (up) "▲ " else "▼ ") + "${kotlin.math.abs(t.percent)}%",
                                color = if (up) SPEND_RED else INCOME_GREEN,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            // ---- Biggest expenses
            if (ui.biggest.isNotEmpty()) item {
                ChartCard("Biggest expenses (last ${ui.months.size} months)", note = "Loan payments not included.") {
                    val fmt = DateTimeFormatter.ofPattern("d MMM yyyy")
                    ui.biggest.forEachIndexed { i, (tx, cat) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", Modifier.width(24.dp), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Column(Modifier.weight(1f)) {
                                Text(Categorizer.title(tx), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(cat.color()))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        cat.label + " · " + (runCatching { LocalDate.parse(tx.date).format(fmt) }.getOrDefault(tx.date)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Text(formatMoney(Analytics.amount(tx).abs(), tx.currency), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

@Composable
private fun InsightCard(insight: Analytics.Insight) {
    val accent = when (insight.tone) {
        Analytics.Tone.GOOD -> INCOME_GREEN
        Analytics.Tone.BAD -> SPEND_RED
        Analytics.Tone.INFO -> MaterialTheme.colorScheme.primary
    }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 4.dp).size(width = 4.dp, height = 18.dp).clip(RoundedCornerShape(2.dp)).background(accent))
            Spacer(Modifier.width(12.dp))
            Text(insight.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ChartCard(title: String, note: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun Legend(items: List<Pair<String, Color>>) {
    FlowRowLegend(items)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowLegend(items: List<Pair<String, Color>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { (label, color) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(4.dp))
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
