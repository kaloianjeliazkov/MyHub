package dev.myhub.banking.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myhub.MyHubApp
import dev.myhub.banking.Analytics
import dev.myhub.banking.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

data class BudgetRow(
    val key: String,            // Category.name or Analytics.TOTAL
    val label: String,
    val category: Category?,    // null for the total
    val spent: BigDecimal,
    val limit: BigDecimal?,     // null = no budget set
) {
    val fraction: Float get() = if (limit == null || limit.signum() <= 0) 0f else spent.toFloat() / limit.toFloat()
    val percent: Int get() = (fraction * 100).toInt()
}

data class BudgetsUi(
    val loaded: Boolean = false,
    val currency: String = "EUR",
    val month: YearMonth = YearMonth.now(),
    val daysLeft: Int = 0,
    val total: BudgetRow? = null,
    val rows: List<BudgetRow> = emptyList(),
)

class BudgetsViewModel : ViewModel() {
    private val repo = MyHubApp.graph.banking

    val ui: StateFlow<BudgetsUi> = combine(repo.categorized, repo.state) { c, st ->
        if (c == null) return@combine BudgetsUi()
        val month = YearMonth.now()
        val currency = Analytics.mainCurrency(c.txs)
        val t = Analytics.monthTotals(c.txs, c.cats, currency, month, st.countTransfersAsSpending)
        fun limit(key: String) = st.budgets[key]?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
        val rows = Analytics.spendCategories.map { cat ->
            BudgetRow(cat.name, cat.label, cat, t.byCategory[cat] ?: BigDecimal.ZERO, limit(cat.name))
        }.sortedWith(
            compareBy<BudgetRow> { it.limit == null }          // budgeted first
                .thenByDescending { it.fraction }
                .thenByDescending { it.spent },
        )
        BudgetsUi(
            loaded = true,
            currency = currency,
            month = month,
            daysLeft = month.lengthOfMonth() - LocalDate.now().dayOfMonth,
            total = BudgetRow(Analytics.TOTAL, "Total spending", null, t.spent, limit(Analytics.TOTAL)),
            rows = rows,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, BudgetsUi())

    init {
        viewModelScope.launch { repo.transactions.load() }
    }

    fun setBudget(key: String, amount: BigDecimal?) {
        viewModelScope.launch { repo.setBudget(key, amount) }
    }
}
