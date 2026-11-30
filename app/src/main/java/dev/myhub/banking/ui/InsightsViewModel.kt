package dev.myhub.banking.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myhub.MyHubApp
import dev.myhub.banking.Analytics
import dev.myhub.banking.Category
import dev.myhub.banking.StoredTx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle

data class MonthBar(
    val month: YearMonth,
    val spent: BigDecimal,
    val income: BigDecimal,
    val byCategory: Map<Category, BigDecimal>,
    val partial: Boolean,
)

data class Trend(val category: Category, val pace: BigDecimal, val average: BigDecimal, val percent: Int)

data class InsightsUi(
    val loaded: Boolean = false,
    val currency: String = "EUR",
    val rangeMonths: Int = 6,
    val insights: List<Analytics.Insight> = emptyList(),
    val months: List<MonthBar> = emptyList(),
    /** Categories shown in the stacked chart (biggest first); the rest are grouped as Other. */
    val chartCategories: List<Category> = emptyList(),
    val years: List<Triple<Int, BigDecimal, BigDecimal>> = emptyList(), // year, spent, income
    val breakdown: List<Pair<Category, BigDecimal>> = emptyList(),
    val breakdownTotal: BigDecimal = BigDecimal.ZERO,
    val trends: List<Trend> = emptyList(),
    val biggest: List<Pair<StoredTx, Category>> = emptyList(),
)

class InsightsViewModel : ViewModel() {
    private val repo = MyHubApp.graph.banking
    private val range = MutableStateFlow(6)

    val ui: StateFlow<InsightsUi> = combine(repo.categorized, repo.state, range) { c, st, n ->
        if (c == null) return@combine InsightsUi(rangeMonths = n)
        val txs = c.txs
        val cats = c.cats
        val currency = Analytics.mainCurrency(txs)
        val ct = st.countTransfersAsSpending
        val today = LocalDate.now()
        val now = YearMonth.from(today)
        val start = Analytics.dataStart(st)
        val earliestTx = txs.minOfOrNull { it.date }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

        // Months in range that have any data at all
        val months = (n - 1 downTo 0).map { now.minusMonths(it.toLong()) }
            .filter { m -> earliestTx == null || !m.atEndOfMonth().isBefore(earliestTx) }
            .map { m ->
                val t = Analytics.monthTotals(txs, cats, currency, m, ct)
                MonthBar(m, t.spent, t.income, t.byCategory, partial = (start != null && start.isAfter(m.atDay(1))) || m == now)
            }

        // Breakdown over the whole range
        val sum = HashMap<Category, BigDecimal>()
        months.forEach { mb -> mb.byCategory.forEach { (k, v) -> sum[k] = (sum[k] ?: BigDecimal.ZERO) + v } }
        val breakdown = sum.entries.sortedByDescending { it.value }.map { it.key to it.value }
        val chartCats = breakdown.take(5).map { it.first }

        // Years (all data, not just the range)
        val years = txs.filter { it.currency == currency }.map { it.date.take(4).toIntOrNull() ?: 0 }.distinct().sorted()
            .filter { it > 0 }
            .map { y ->
                val t = Analytics.totals(txs, cats, currency, LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31), ct)
                Triple(y, t.spent, t.income)
            }

        // Trends: this month's pace vs the average of the previous 3 full months
        val prevFull = (1..3).map { now.minusMonths(it.toLong()) }
            .filter { m -> start == null || !start.isAfter(m.atDay(1)) }
        val trends = if (prevFull.isEmpty() || today.dayOfMonth < 5) emptyList() else {
            val mtd = Analytics.totals(txs, cats, currency, now.atDay(1), today, ct).byCategory
            val factor = BigDecimal(now.lengthOfMonth()).divide(BigDecimal(today.dayOfMonth), 4, java.math.RoundingMode.HALF_UP)
            val prevTotals = prevFull.map { Analytics.monthTotals(txs, cats, currency, it, ct).byCategory }
            (mtd.keys + prevTotals.flatMap { it.keys }).distinct().filter { it != Category.LOANS }.mapNotNull { cat ->
                val avg = prevTotals.fold(BigDecimal.ZERO) { a, m -> a + (m[cat] ?: BigDecimal.ZERO) }
                    .divide(BigDecimal(prevTotals.size), 2, java.math.RoundingMode.HALF_UP)
                val pace = (mtd[cat] ?: BigDecimal.ZERO).multiply(factor).setScale(2, java.math.RoundingMode.HALF_UP)
                if (avg.max(pace) < BigDecimal(15)) return@mapNotNull null
                val pct = if (avg.signum() == 0) 100
                else pace.subtract(avg).multiply(BigDecimal(100)).divide(avg, 0, java.math.RoundingMode.HALF_UP).toInt()
                Trend(cat, pace, avg, pct)
            }.sortedByDescending { kotlin.math.abs(it.percent) }.take(6)
        }

        // Biggest single expenses in the range (loan payments left out)
        val rangeStart = months.firstOrNull()?.month?.atDay(1)?.toString() ?: today.toString()
        val biggest = txs.asSequence()
            .filter { it.currency == currency && it.date >= rangeStart }
            .map { it to (cats[it.id] ?: Category.OTHER) }
            .filter { (tx, cat) -> Analytics.isSpend(tx, cat, ct) && cat != Category.LOANS }
            .sortedByDescending { Analytics.amount(it.first).abs() }
            .take(10).toList()

        InsightsUi(
            loaded = true,
            currency = currency,
            rangeMonths = n,
            insights = Analytics.insights(st, txs, cats, today),
            months = months,
            chartCategories = chartCats,
            years = years,
            breakdown = breakdown,
            breakdownTotal = breakdown.fold(BigDecimal.ZERO) { a, p -> a + p.second },
            trends = trends,
            biggest = biggest,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, InsightsUi())

    init {
        viewModelScope.launch { repo.transactions.load() }
    }

    fun setRange(months: Int) { range.value = months }

    companion object {
        fun shortMonth(m: YearMonth) = Analytics.monthName(m, TextStyle.SHORT)
    }
}
