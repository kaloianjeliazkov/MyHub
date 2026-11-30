package dev.myhub.banking

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Shared money maths for Spending, Budgets and Insights. */
object Analytics {

    const val TOTAL = "TOTAL"

    fun amount(tx: StoredTx): BigDecimal = tx.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO

    fun mainCurrency(txs: List<StoredTx>): String =
        txs.groupingBy { it.currency }.eachCount().maxByOrNull { it.value }?.key ?: "EUR"

    fun isSpend(tx: StoredTx, cat: Category, countTransfers: Boolean): Boolean =
        tx.amount.startsWith("-") && cat != Category.INCOME && (cat != Category.TRANSFERS || countTransfers)

    fun isIncome(tx: StoredTx, cat: Category): Boolean =
        !tx.amount.startsWith("-") && cat != Category.TRANSFERS && cat != Category.LOANS

    /** Categories you can spend in (and so set budgets for). */
    val spendCategories: List<Category> = Category.entries.filter { it != Category.INCOME && it != Category.TRANSFERS }

    fun monthName(m: YearMonth, style: TextStyle = TextStyle.FULL_STANDALONE): String =
        m.month.getDisplayName(style, Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    // ---------------------------------------------------------------- totals

    data class Totals(
        val spent: BigDecimal,
        val income: BigDecimal,
        val byCategory: Map<Category, BigDecimal>,
    )

    /** Spending and income between two dates (inclusive), one currency. */
    fun totals(
        txs: List<StoredTx>,
        cats: Map<String, Category>,
        currency: String,
        from: LocalDate,
        to: LocalDate,
        countTransfers: Boolean,
    ): Totals {
        val f = from.toString()
        val t = to.toString()
        var spent = BigDecimal.ZERO
        var income = BigDecimal.ZERO
        val byCat = HashMap<Category, BigDecimal>()
        for (tx in txs) {
            if (tx.currency != currency || tx.date < f || tx.date > t) continue
            val cat = cats[tx.id] ?: Category.OTHER
            if (isSpend(tx, cat, countTransfers)) {
                val a = amount(tx).abs()
                spent += a
                byCat[cat] = (byCat[cat] ?: BigDecimal.ZERO) + a
            } else if (isIncome(tx, cat)) {
                income += amount(tx)
            }
        }
        return Totals(spent, income, byCat)
    }

    fun monthTotals(
        txs: List<StoredTx>, cats: Map<String, Category>, currency: String, month: YearMonth, countTransfers: Boolean,
    ): Totals = totals(txs, cats, currency, month.atDay(1), month.atEndOfMonth(), countTransfers)

    /** Latest "data starts" date across accounts: months before it are incomplete. */
    fun dataStart(state: BankingState): LocalDate? =
        state.historyFrom.values.maxOrNull()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    // ---------------------------------------------------------------- budgets

    data class BudgetStatus(
        val key: String, // Category.name or TOTAL
        val label: String,
        val limit: BigDecimal,
        val spent: BigDecimal,
    ) {
        val fraction: Float get() = if (limit.signum() <= 0) 0f else (spent.toFloat() / limit.toFloat())
        val percent: Int get() = (fraction * 100).toInt()
        /** 0, 50, 80 or 100: the highest warning level reached. */
        val level: Int get() = when {
            percent >= 100 -> 100
            percent >= 80 -> 80
            percent >= 50 -> 50
            else -> 0
        }
        val remaining: BigDecimal get() = limit - spent
    }

    fun budgetStatuses(
        state: BankingState, txs: List<StoredTx>, cats: Map<String, Category>, month: YearMonth,
    ): List<BudgetStatus> {
        if (state.budgets.isEmpty()) return emptyList()
        val currency = mainCurrency(txs)
        val t = monthTotals(txs, cats, currency, month, state.countTransfersAsSpending)
        return state.budgets.mapNotNull { (key, raw) ->
            val limit = raw.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
            if (key == TOTAL) BudgetStatus(TOTAL, "Total spending", limit, t.spent)
            else {
                val cat = Category.entries.firstOrNull { it.name == key } ?: return@mapNotNull null
                BudgetStatus(key, cat.label, limit, t.byCategory[cat] ?: BigDecimal.ZERO)
            }
        }.sortedWith(compareBy<BudgetStatus> { it.key != TOTAL }.thenByDescending { it.fraction })
    }

    // ---------------------------------------------------------------- insights

    enum class Tone { GOOD, BAD, INFO }

    data class Insight(val text: String, val tone: Tone)

    /**
     * Plain-language observations, most useful first.
     * Comparisons use the same days of last month (so "this month so far" is fair); in the
     * first week of a month they compare the last two full months instead.
     */
    fun insights(
        state: BankingState, txs: List<StoredTx>, cats: Map<String, Category>, today: LocalDate = LocalDate.now(),
    ): List<Insight> {
        if (txs.isEmpty()) return emptyList()
        val out = mutableListOf<Insight>()
        val currency = mainCurrency(txs)
        val ct = state.countTransfersAsSpending
        val thisMonth = YearMonth.from(today)
        val day = today.dayOfMonth
        val start = dataStart(state)
        fun money(v: BigDecimal) = formatMoney(v.setScale(0, RoundingMode.HALF_UP), currency)

        // 1. Budgets close to / over the limit
        val daysLeft = thisMonth.lengthOfMonth() - day
        for (b in budgetStatuses(state, txs, cats, thisMonth)) {
            when {
                b.level >= 100 -> out += Insight("You're over your ${b.label.lowercase()} budget by ${money(b.spent - b.limit)} (${money(b.spent)} of ${money(b.limit)}).", Tone.BAD)
                b.level >= 80 -> out += Insight("${b.percent}% of your ${b.label.lowercase()} budget is used (${money(b.spent)} of ${money(b.limit)}) with $daysLeft days left.", Tone.BAD)
            }
        }

        // 2. Projection to the end of the month
        if (day >= 3) {
            val mtd = totals(txs, cats, currency, thisMonth.atDay(1), today, ct)
            val regular = mtd.spent - (mtd.byCategory[Category.LOANS] ?: BigDecimal.ZERO)
            val perDay = regular.divide(BigDecimal(day), 2, RoundingMode.HALF_UP)
            val shownUids = state.widgetAccounts.ifEmpty { state.allAccounts }.map { it.uid }.toSet()
            val balance = state.balances.filter { it.uid in shownUids && it.currency == currency }
                .fold(BigDecimal.ZERO) { a, b -> a + (b.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO) }
            if (state.balances.isNotEmpty() && daysLeft > 0) {
                val end = balance - perDay * BigDecimal(daysLeft)
                out += if (end.signum() >= 0) Insight(
                    "At your current spending rate (${formatMoney(perDay, currency)}/day), you'll finish the month with about ${money(end)} (not counting new income).",
                    Tone.INFO,
                ) else Insight(
                    "At your current spending rate (${formatMoney(perDay, currency)}/day), your balance would run out before the month ends unless new income arrives.",
                    Tone.BAD,
                )
            }
            if (mtd.income.signum() > 0) {
                val pct = mtd.spent.multiply(BigDecimal(100)).divide(mtd.income, 0, RoundingMode.HALF_UP)
                out += Insight("You've spent $pct% of this month's income so far.", if (pct.toInt() > 100) Tone.BAD else Tone.INFO)
            }
        }

        // 3. Category changes vs the same period before
        val (aFrom, aTo, bFrom, bTo, label) = if (day >= 7) {
            val prev = thisMonth.minusMonths(1)
            Window(thisMonth.atDay(1), today, prev.atDay(1), prev.atDay(minOf(day, prev.lengthOfMonth())), "this month than by this point last month")
        } else {
            val a = thisMonth.minusMonths(1)
            val b = thisMonth.minusMonths(2)
            Window(a.atDay(1), a.atEndOfMonth(), b.atDay(1), b.atEndOfMonth(), "in ${monthName(a)} than in ${monthName(b)}")
        }
        if (start == null || !start.isAfter(bFrom)) {
            val a = totals(txs, cats, currency, aFrom, aTo, ct).byCategory
            val b = totals(txs, cats, currency, bFrom, bTo, ct).byCategory
            val changes = (a.keys + b.keys).filter { it != Category.LOANS }.mapNotNull { cat ->
                val now = a[cat] ?: BigDecimal.ZERO
                val before = b[cat] ?: BigDecimal.ZERO
                val diff = now - before
                if (now.max(before) < BigDecimal(20) || diff.abs() < BigDecimal(10)) return@mapNotNull null
                val pct = if (before.signum() == 0) null
                else diff.multiply(BigDecimal(100)).divide(before, 0, RoundingMode.HALF_UP).toInt()
                if (pct != null && kotlin.math.abs(pct) < 15) return@mapNotNull null
                Triple(cat, diff, pct)
            }.sortedByDescending { it.second.abs() }.take(3)
            for ((cat, diff, pct) in changes) {
                val name = cat.label.lowercase()
                out += if (diff.signum() > 0) Insight(
                    if (pct != null) "You spent $pct% more on $name $label (+${money(diff)})."
                    else "You spent ${money(diff)} on $name $label, up from nothing.",
                    Tone.BAD,
                ) else Insight(
                    "Your $name spending decreased by ${money(diff.abs())} (${label.replace("than", "compared with")}).",
                    Tone.GOOD,
                )
            }
        }

        // 4. Subscriptions
        val subFrom = today.minusDays(89).let { if (start != null && start.isAfter(it)) start else it }
        val subs = txs.filter {
            it.currency == currency && it.date >= subFrom.toString() && it.amount.startsWith("-") &&
                cats[it.id] == Category.SUBSCRIPTIONS
        }
        if (subs.isNotEmpty()) {
            val months = maxOf(1.0, (java.time.temporal.ChronoUnit.DAYS.between(subFrom, today) + 1) / 30.4)
            val perMerchant = subs.groupBy { Categorizer.merchantKey(it) }
                .mapValues { (_, l) -> l.sumOf { amount(it).abs() }.toDouble() / months }
                .entries.sortedByDescending { it.value }
            val monthly = perMerchant.sumOf { it.value }
            if (monthly >= 5) {
                val names = perMerchant.take(4).joinToString(", ") { e ->
                    Categorizer.title(subs.first { Categorizer.merchantKey(it) == e.key })
                }
                val top = perMerchant.first()
                val topName = Categorizer.title(subs.first { Categorizer.merchantKey(it) == top.key })
                out += Insight(
                    "Subscriptions cost you about ${money(BigDecimal(monthly))}/month ($names). " +
                        "You could save ${money(BigDecimal(top.value))}/month by cancelling $topName alone" +
                        (if (perMerchant.size > 1) ", or ${money(BigDecimal(monthly))}/month by dropping them all." else "."),
                    Tone.INFO,
                )
            }
        }

        // 5. Biggest expense this month
        txs.filter {
            it.currency == currency && it.date.startsWith(thisMonth.toString()) &&
                isSpend(it, cats[it.id] ?: Category.OTHER, ct) && cats[it.id] != Category.LOANS
        }.maxByOrNull { amount(it).abs() }?.let { big ->
            val d = runCatching { LocalDate.parse(big.date) }.getOrNull()
            out += Insight(
                "Your biggest expense this month: ${money(amount(big).abs())} at ${Categorizer.title(big)}" +
                    (d?.let { " on ${it.dayOfMonth} ${monthName(YearMonth.from(it), TextStyle.SHORT)}" } ?: "") + ".",
                Tone.INFO,
            )
        }
        return out
    }

    private data class Window(val aFrom: LocalDate, val aTo: LocalDate, val bFrom: LocalDate, val bTo: LocalDate, val label: String)
}
