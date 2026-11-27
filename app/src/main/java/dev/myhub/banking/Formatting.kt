package dev.myhub.banking

import java.math.BigDecimal
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Currency
import java.util.Date

fun formatMoney(amount: BigDecimal, currency: String): String = runCatching {
    NumberFormat.getCurrencyInstance().apply {
        this.currency = Currency.getInstance(currency)
    }.format(amount)
}.getOrElse { "${amount.toPlainString()} $currency" }

fun formatMoney(amount: String, currency: String): String =
    formatMoney(amount.toBigDecimalOrNull() ?: BigDecimal.ZERO, currency)

fun formatTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))

data class BalanceSummary(
    val label: String,
    val amount: String,
    val updated: String,
    /** e.g. "2/5"; empty when there is only one page */
    val page: String = "",
)

/** What the widget shows on its current page: the total, or one account. */
fun BankingState.summary(): BalanceSummary {
    if (!isConnected) return BalanceSummary("Bank balance", "Tap to set up", "")
    val updated = lastUpdated?.let { "Updated " + formatTime(it) } ?: "Not refreshed yet"
    val warn = if (lastError != null) " ⚠" else ""

    val pages = widgetPages
    val current = widgetAccountUid?.takeIf { it in pages } ?: pages.first()
    val chosen = current?.let { uid -> allAccounts.firstOrNull { it.uid == uid } }
    val page = if (pages.size > 1) "${pages.indexOf(current) + 1}/${pages.size}" else ""
    val shownUids = widgetAccounts.map { it.uid }.toSet()

    val label: String
    val amount: String
    if (chosen != null) {
        label = displayName(chosen)
        val b = balances.firstOrNull { it.uid == chosen.uid }
        amount = b?.let { formatMoney(it.amount, it.currency) } ?: "—"
    } else {
        val included = balances.filter { it.uid in shownUids }
        label = when {
            widgetAccounts.size == allAccounts.size && connections.size == 1 -> connections.first().bankName
            widgetAccounts.size == allAccounts.size -> "All accounts"
            else -> "Total"
        }
        amount = if (included.isEmpty()) "—" else included
            .groupBy { it.currency }
            .map { (cur, list) ->
                formatMoney(list.sumOf { it.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO }, cur)
            }
            .joinToString(" · ")
    }
    return BalanceSummary(
        label = label,
        amount = if (hideAmountsInWidget) "••••••" else amount,
        updated = updated + warn,
        page = page,
    )
}
