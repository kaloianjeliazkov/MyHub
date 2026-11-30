package dev.myhub.banking

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val EbJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = true
}

// ---------- Enable Banking API (https://enablebanking.com/docs/api/reference/) ----------

@Serializable
data class Aspsp(
    val name: String,
    val country: String,
    val logo: String? = null,
    @SerialName("maximum_consent_validity") val maximumConsentValidity: Long? = null, // seconds
    @SerialName("psu_types") val psuTypes: List<String> = emptyList(),
)

@Serializable
data class AspspList(val aspsps: List<Aspsp> = emptyList())

@Serializable
data class AspspRef(val name: String, val country: String)

@Serializable
data class Access(@SerialName("valid_until") val validUntil: String)

@Serializable
data class AuthRequest(
    val access: Access,
    val aspsp: AspspRef,
    val state: String,
    @SerialName("redirect_url") val redirectUrl: String,
    @SerialName("psu_type") val psuType: String = "personal",
)

@Serializable
data class AuthResponse(
    val url: String,
    @SerialName("authorization_id") val authorizationId: String? = null,
)

@Serializable
data class SessionRequest(val code: String)

@Serializable
data class GenericId(val identification: String? = null)

@Serializable
data class AccountIdentification(val iban: String? = null, val other: GenericId? = null)

@Serializable
data class AccountResource(
    val uid: String? = null,
    val name: String? = null,
    val product: String? = null,
    val currency: String? = null,
    @SerialName("account_id") val accountId: AccountIdentification? = null,
)

@Serializable
data class SessionResponse(
    @SerialName("session_id") val sessionId: String,
    val accounts: List<AccountResource> = emptyList(),
    val aspsp: AspspRef? = null,
    val access: Access? = null,
)

@Serializable
data class Amount(val currency: String, val amount: String)

@Serializable
data class Balance(
    val name: String? = null,
    @SerialName("balance_amount") val balanceAmount: Amount,
    @SerialName("balance_type") val balanceType: String? = null,
    @SerialName("reference_date") val referenceDate: String? = null,
)

@Serializable
data class BalancesResponse(val balances: List<Balance> = emptyList())

@Serializable
data class Party(val name: String? = null)

@Serializable
data class BankTxCode(
    val description: String? = null,
    val code: String? = null,
    @SerialName("sub_code") val subCode: String? = null,
)

@Serializable
data class Transaction(
    @SerialName("entry_reference") val entryReference: String? = null,
    @SerialName("transaction_id") val transactionId: String? = null,
    @SerialName("merchant_category_code") val mcc: String? = null,
    @SerialName("transaction_amount") val amount: Amount,
    @SerialName("credit_debit_indicator") val creditDebit: String? = null,
    val status: String? = null,
    @SerialName("booking_date") val bookingDate: String? = null,
    @SerialName("value_date") val valueDate: String? = null,
    @SerialName("transaction_date") val transactionDate: String? = null,
    val creditor: Party? = null,
    val debtor: Party? = null,
    @SerialName("creditor_account") val creditorAccount: AccountIdentification? = null,
    @SerialName("debtor_account") val debtorAccount: AccountIdentification? = null,
    @SerialName("reference_number") val referenceNumber: String? = null,
    @SerialName("remittance_information") val remittance: List<String>? = null,
    @SerialName("bank_transaction_code") val bankCode: BankTxCode? = null,
    val note: String? = null,
)

@Serializable
data class TransactionsResponse(
    val transactions: List<Transaction> = emptyList(),
    @SerialName("continuation_key") val continuationKey: String? = null,
)

// ---------- What we persist locally ----------

@Serializable
data class StoredAccount(
    val uid: String,
    val name: String,
    val iban: String? = null,
    val currency: String? = null,
    val bank: String = "",
) {
    /** Survives reconnecting (Enable Banking gives new uids per session). */
    val key: String get() = (iban ?: "$bank|$name") + "|" + (currency ?: "")
}

@Serializable
data class StoredBalance(
    val uid: String,
    val amount: String,
    val currency: String,
    val type: String? = null,
)

@Serializable
data class Connection(
    val sessionId: String,
    val bankName: String,
    val country: String = "",
    val validUntil: String? = null,
    val accounts: List<StoredAccount> = emptyList(),
    val lastError: String? = null,
)

/** One transaction, normalised. amount is signed: negative = money out. */
@Serializable
data class StoredTx(
    val id: String,
    val accountKey: String,
    val date: String, // yyyy-MM-dd
    val amount: String,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    val mcc: String? = null,
    val bankCode: String? = null,
    val pending: Boolean = false,
    // extra details (filled for transactions synced from v0.3 on)
    val status: String? = null,
    val bookingDate: String? = null,
    val valueDate: String? = null,
    val transactionDate: String? = null,
    val counterpartyIban: String? = null,
    val reference: String? = null,
    val bankTxId: String? = null,
    val note: String? = null,
)

@Serializable
data class BankingState(
    val appId: String = Preconfig.APP_ID,
    val redirectUrl: String = Preconfig.REDIRECT_URL,
    val country: String = Preconfig.COUNTRY,
    val connections: List<Connection> = emptyList(),
    val balances: List<StoredBalance> = emptyList(),
    /** Which page the widget shows. null = total of all accounts. */
    val widgetAccountUid: String? = null,
    val hideAmountsInWidget: Boolean = false,
    /** Widget refresh button feedback: spinner since this time, then a green tick until that time. */
    val widgetRefreshStartedAt: Long? = null,
    val widgetTickUntil: Long? = null,
    val lastUpdated: Long? = null,
    val lastError: String? = null,
    val lastTxSync: Long? = null,
    /** merchant key -> Category.name, set when you recategorise a transaction */
    val categoryOverrides: Map<String, String> = emptyMap(),
    val countTransfersAsSpending: Boolean = false,
    /** Bumped when we start storing new transaction fields → one full re-download. */
    val txSchema: Int = 0,
    /** Your own names for accounts (account key -> nickname), shown on the widget etc. */
    val accountNicknames: Map<String, String> = emptyMap(),
    /** Accounts (by key) you've unticked for the widget. */
    val widgetHiddenKeys: Set<String> = emptySet(),
    val widgetShowTotal: Boolean = true,
    /** Earliest date we've downloaded per account (account key -> yyyy-MM-dd), to flag partial months. */
    val historyFrom: Map<String, String> = emptyMap(),
    /** Monthly limits: Category.name (or "TOTAL") -> amount in your main currency. */
    val budgets: Map<String, String> = emptyMap(),
    /** "yyyy-MM|key" -> highest warning already sent (50 / 80 / 100), so each fires once a month. */
    val budgetAlerts: Map<String, Int> = emptyMap(),
    /** CSRF-style state we sent to /auth and expect back in the callback */
    val pendingAuthState: String? = null,
    val pendingBank: AspspRef? = null,
    // ---- legacy single-bank fields (v0.1); moved into [connections] on load ----
    val sessionId: String? = null,
    val validUntil: String? = null,
    val bankName: String? = null,
    val accounts: List<StoredAccount> = emptyList(),
) {
    val allAccounts: List<StoredAccount> get() = connections.flatMap { it.accounts }

    val widgetAccounts: List<StoredAccount> get() = allAccounts.filter { it.key !in widgetHiddenKeys }

    /** Widget pages in order: null = Total (of the ticked accounts), then each ticked account's uid. */
    val widgetPages: List<String?>
        get() {
            val accs = widgetAccounts.map { it.uid }
            val total: List<String?> = if (widgetShowTotal || accs.isEmpty()) listOf(null) else emptyList()
            return total + accs
        }

    /** Nickname if you set one, otherwise "Bank · account name". */
    fun displayName(acc: StoredAccount): String =
        accountNicknames[acc.key]?.takeIf { it.isNotBlank() }
            ?: listOf(acc.bank, acc.name).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val isConnected: Boolean get() = allAccounts.isNotEmpty()

    fun migrated(): BankingState {
        if (sessionId == null || accounts.isEmpty()) return this
        val bank = bankName ?: "Bank"
        val conn = Connection(sessionId, bank, "", validUntil, accounts.map { it.copy(bank = bank) })
        return copy(
            connections = connections.filterNot { it.sessionId == sessionId } + conn,
            sessionId = null, validUntil = null, bankName = null, accounts = emptyList(),
        )
    }

    companion object {
        const val DEFAULT_REDIRECT = "myhub://enablebanking/callback"
    }
}

/** PSD2 balance types, most useful first ("what can I spend right now"). */
private val BALANCE_PRIORITY = listOf("ITAV", "CLAV", "XPCD", "ITBD", "CLBD", "OPAV", "PRCD", "OTHR")

fun List<Balance>.pickBest(): Balance? =
    minByOrNull { b -> BALANCE_PRIORITY.indexOf(b.balanceType).let { if (it < 0) 99 else it } }
