package dev.myhub.banking.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myhub.MyHubApp
import dev.myhub.banking.Categorizer
import dev.myhub.banking.Category
import dev.myhub.banking.StoredTx
import dev.myhub.banking.StoredAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.YearMonth

data class CategoryRow(
    val category: Category,
    val total: BigDecimal,
    val share: Float,
    val txs: List<StoredTx>,
)

data class ShopRow(
    val key: String,
    val title: String,
    val category: Category,
    val total: BigDecimal,
    val share: Float,
    val txs: List<StoredTx>,
)

data class SpendingUi(
    val loaded: Boolean = false,
    val connected: Boolean = false,
    val month: YearMonth = YearMonth.now(),
    val currencies: List<String> = emptyList(),
    val currency: String = "EUR",
    val spent: BigDecimal = BigDecimal.ZERO,
    val income: BigDecimal = BigDecimal.ZERO,
    val rows: List<CategoryRow> = emptyList(),
    /** Same spending, grouped by shop instead of category (biggest first). */
    val shops: List<ShopRow> = emptyList(),
    /** Income and (when not counted) transfers, shown under the spending list. */
    val extraRows: List<CategoryRow> = emptyList(),
    val accountLabels: Map<String, String> = emptyMap(),
    /** Accounts that have transactions (any month), for the picker. */
    val accountOptions: List<String> = emptyList(),
    /** null = all accounts */
    val account: String? = null,
    /** Spent per account this month (only when "All accounts" is selected). */
    val byAccount: List<Pair<String, BigDecimal>> = emptyList(),
    val lastSync: Long? = null,
    val countTransfers: Boolean = false,
    val hasAnyTransactions: Boolean = false,
    val overrides: Map<String, String> = emptyMap(),
    /** transaction id -> category (computed over all history so transfer pairs are found) */
    val categories: Map<String, Category> = emptyMap(),
    /** e.g. "UBB · Current: data from 30 Aug" when this month is only partly downloaded */
    val historyNotes: List<String> = emptyList(),
)

class SpendingViewModel : ViewModel() {
    private val repo = MyHubApp.graph.banking
    private val month = MutableStateFlow(YearMonth.now())
    private val currency = MutableStateFlow<String?>(null)
    private val account = MutableStateFlow<String?>(null)

    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)

    /** What categorising depends on. Month / currency / account switches don't change it. */
    private data class CatInputs(val overrides: Map<String, String>, val accounts: List<StoredAccount>)

    /** Categories for all transactions: computed once in the background, reused for every month. */
    private val categorized: Flow<Pair<List<StoredTx>?, Map<String, Category>>> =
        combine(
            repo.transactions.all,
            repo.state.map { CatInputs(it.categoryOverrides, it.allAccounts) }.distinctUntilChanged(),
        ) { all, inp ->
            if (all == null) null to emptyMap()
            else all to Categorizer.categorizeAll(
                txs = all,
                overrides = inp.overrides,
                ownIbans = inp.accounts.mapNotNull { it.iban }.toSet(),
                bankOfAccount = inp.accounts.associate { it.key to it.bank },
            )
        }.flowOn(Dispatchers.Default)

    val ui: StateFlow<SpendingUi> =
        combine(categorized, repo.state, month, currency, account) { (all, categories), st, m, cur, acc ->
            if (all == null) return@combine SpendingUi(loaded = false, month = m)
            val labels = st.allAccounts.associate { it.key to st.displayName(it) }
            val options = all.map { it.accountKey }.distinct().sortedBy { labels[it] ?: it }
            val selectedAccount = acc?.takeIf { it in options }
            val monthKey = m.toString() // yyyy-MM
            val inMonth = all.filter { it.date.startsWith(monthKey) && (selectedAccount == null || it.accountKey == selectedAccount) }
            val currencies = inMonth.groupingBy { it.currency }.eachCount().entries
                .sortedByDescending { it.value }.map { it.key }
            val selected = cur?.takeIf { it in currencies } ?: currencies.firstOrNull() ?: "EUR"
            val txs = inMonth.filter { it.currency == selected }
            val withCat = txs.map { it to (categories[it.id] ?: Category.OTHER) }

            val spendTx = withCat.filter { (tx, cat) ->
                tx.amount.startsWith("-") && cat != Category.INCOME &&
                    (cat != Category.TRANSFERS || st.countTransfersAsSpending)
            }
            val spent = spendTx.sumOf { it.first.amount.toBigDecimal().abs() }
            val rows = spendTx.groupBy({ it.second }, { it.first })
                .map { (cat, list) ->
                    val total = list.sumOf { it.amount.toBigDecimal().abs() }
                    CategoryRow(cat, total, if (spent.signum() == 0) 0f else total.toFloat() / spent.toFloat(), list)
                }
                .sortedByDescending { it.total }

            val shops = spendTx.groupBy { Categorizer.merchantKey(it.first) }
                .map { (key, list) ->
                    val total = list.sumOf { it.first.amount.toBigDecimal().abs() }
                    ShopRow(
                        key = key,
                        title = Categorizer.title(list.first().first),
                        category = list.groupingBy { it.second }.eachCount().maxByOrNull { it.value }?.key ?: Category.OTHER,
                        total = total,
                        share = if (spent.signum() == 0) 0f else total.toFloat() / spent.toFloat(),
                        txs = list.map { it.first },
                    )
                }
                .sortedByDescending { it.total }

            // money "in" on a loan account is the repayment arriving there, not income
            val incomeTx = withCat.filter { (tx, cat) ->
                !tx.amount.startsWith("-") && cat != Category.TRANSFERS && cat != Category.LOANS
            }.map { it.first }
            val income = incomeTx.sumOf { it.amount.toBigDecimal() }
            val transferTx = withCat.filter { it.second == Category.TRANSFERS }.map { it.first }
            val byAccount = if (selectedAccount != null) emptyList() else spendTx
                .groupBy({ it.first.accountKey }, { it.first.amount.toBigDecimal().abs() })
                .map { (k, v) -> k to v.fold(BigDecimal.ZERO, BigDecimal::add) }
                .sortedByDescending { it.second }
            val monthStart = m.atDay(1).toString()
            val monthEnd = m.atEndOfMonth().toString()
            val dayFmt = java.time.format.DateTimeFormatter.ofPattern("d MMM")
            val notes = (if (selectedAccount != null) listOf(selectedAccount) else st.allAccounts.map { it.key })
                .mapNotNull { k ->
                    val start = st.historyFrom[k] ?: return@mapNotNull null
                    if (start <= monthStart) return@mapNotNull null
                    val name = labels[k] ?: k.substringBefore('|')
                    val day = runCatching { java.time.LocalDate.parse(start).format(dayFmt) }.getOrDefault(start)
                    if (start > monthEnd) "$name: no data for this month (starts $day)" else "$name: data from $day"
                }
            val extra = buildList {
                if (incomeTx.isNotEmpty()) add(CategoryRow(Category.INCOME, income, 0f, incomeTx))
                if (!st.countTransfersAsSpending && transferTx.isNotEmpty()) {
                    add(CategoryRow(Category.TRANSFERS, transferTx.sumOf { it.amount.toBigDecimal() }, 0f, transferTx))
                }
            }

            SpendingUi(
                loaded = true,
                connected = st.isConnected,
                month = m,
                currencies = currencies,
                currency = selected,
                spent = spent,
                income = income,
                rows = rows,
                shops = shops,
                extraRows = extra,
                accountLabels = labels,
                accountOptions = options,
                account = selectedAccount,
                byAccount = byAccount,
                lastSync = st.lastTxSync,
                countTransfers = st.countTransfersAsSpending,
                hasAnyTransactions = all.isNotEmpty(),
                overrides = st.categoryOverrides,
                categories = categories,
                historyNotes = notes,
            )
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, SpendingUi())

    init {
        viewModelScope.launch {
            repo.transactions.load()
            // Pull new transactions if the last sync is older than ~11h (no-op otherwise).
            runCatching { repo.syncTransactions(force = false) }
        }
    }

    fun prevMonth() { month.value = month.value.minusMonths(1) }
    fun nextMonth() { if (month.value < YearMonth.now()) month.value = month.value.plusMonths(1) }
    fun selectCurrency(c: String) { currency.value = c }
    fun selectAccount(key: String?) { account.value = key }

    fun refresh() {
        viewModelScope.launch {
            busy = true
            try {
                if (!repo.syncTransactions(force = true)) message = repo.current().lastError ?: "Sync failed"
            } catch (e: Exception) {
                message = e.message
            } finally {
                busy = false
            }
        }
    }

    fun setCategory(tx: StoredTx, category: Category) {
        viewModelScope.launch { repo.setCategory(tx, category) }
    }

    fun setCountTransfers(count: Boolean) {
        viewModelScope.launch { repo.setCountTransfers(count) }
    }
}
