package dev.myhub.banking

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.myhub.core.Notifier
import dev.myhub.widget.BalanceWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

private val Context.bankingStore by preferencesDataStore(name = "banking")

class BankingRepository(private val context: Context) {

    val vault = KeyVault(context)
    val transactions = TransactionStore(context)
    private val stateKey = stringPreferencesKey("state")
    private val refreshLock = Mutex()
    private val txLock = Mutex()

    private fun decode(raw: String?): BankingState =
        raw?.let { runCatching { EbJson.decodeFromString<BankingState>(it) }.getOrNull() }?.migrated()
            ?: BankingState()

    val state: Flow<BankingState> = context.bankingStore.data.map { prefs -> decode(prefs[stateKey]) }

    suspend fun current(): BankingState = state.first()

    suspend fun update(transform: (BankingState) -> BankingState) {
        context.bankingStore.edit { prefs ->
            prefs[stateKey] = EbJson.encodeToString(transform(decode(prefs[stateKey])))
        }
        BalanceWidget.refreshAll(context)
    }

    // ---------- backup ----------

    /** Settings + connections + names, categories, budgets… (never the private key, which stays in the Keystore). */
    suspend fun exportState(): String =
        EbJson.encodeToString(current().copy(pendingAuthState = null, pendingBank = null))

    suspend fun importState(raw: String) {
        val restored = EbJson.decodeFromString<BankingState>(raw).migrated()
            .copy(pendingAuthState = null, pendingBank = null, widgetRefreshStartedAt = null, widgetTickUntil = null)
        context.bankingStore.edit { it[stateKey] = EbJson.encodeToString(restored) }
        BalanceWidget.refreshAll(context)
    }

    private suspend fun api(): EnableBankingApi {
        val s = current()
        require(s.appId.isNotBlank()) { "Set your Enable Banking application ID first" }
        require(vault.hasKey) { "Import your application's private key (.pem) first" }
        return EnableBankingApi(s.appId.trim(), vault)
    }

    // ---------- setup ----------

    suspend fun saveSettings(appId: String, redirectUrl: String, country: String) = update {
        it.copy(
            appId = appId.trim(),
            redirectUrl = redirectUrl.trim().ifBlank { Preconfig.REDIRECT_URL },
            country = country.trim().uppercase().ifBlank { Preconfig.COUNTRY },
        )
    }

    fun importKey(pem: String) = vault.importPem(pem)

    /** Fills in the baked-in app ID / redirect / country and imports the bundled key once. */
    suspend fun ensurePreconfigured() {
        if (!vault.hasKey) {
            runCatching {
                context.assets.open(Preconfig.KEY_ASSET).bufferedReader().use { it.readText() }
            }.getOrNull()?.let { pem -> runCatching { vault.importPem(pem) } }
        }
        val s = current()
        if (s.appId.isBlank() || s.redirectUrl == BankingState.DEFAULT_REDIRECT) {
            update {
                it.copy(
                    appId = it.appId.ifBlank { Preconfig.APP_ID },
                    redirectUrl = Preconfig.REDIRECT_URL,
                    country = Preconfig.COUNTRY,
                )
            }
        }
    }

    suspend fun listBanks(country: String): List<Aspsp> =
        api().listBanks(country.trim().uppercase()).sortedBy { it.name.lowercase() }

    /** Starts the login for one of the one-tap banks. Returns the URL to open. */
    suspend fun startQuickBankAuth(qb: Preconfig.QuickBank): String {
        val api = api()
        for (country in qb.countries) {
            val banks = runCatching { api.listBanks(country) }.getOrDefault(emptyList())
            val bank = banks.firstOrNull { it.name.equals(qb.match, ignoreCase = true) }
                ?: banks.firstOrNull { it.name.contains(qb.match, ignoreCase = true) && !it.name.contains("business", true) }
            if (bank != null) return startAuth(bank)
        }
        error("${qb.label} wasn't found in Enable Banking's bank list")
    }

    /** Starts a fresh login for a bank that's already listed (e.g. its session was closed). */
    suspend fun startReconnect(conn: Connection): String {
        Preconfig.QUICK_BANKS.firstOrNull { conn.bankName.contains(it.match, ignoreCase = true) }
            ?.let { return startQuickBankAuth(it) }
        val country = conn.country.ifBlank { current().country }
        val bank = api().listBanks(country).firstOrNull { it.name.equals(conn.bankName, true) }
            ?: error("${conn.bankName} wasn't found in Enable Banking's bank list")
        return startAuth(bank)
    }

    // ---------- bank authorisation ----------

    suspend fun startAuth(bank: Aspsp): String {
        val s = current()
        val authState = UUID.randomUUID().toString()
        // Ask for as long as the bank allows (PSD2 max is usually 90 or 180 days).
        val maxSeconds = bank.maximumConsentValidity ?: (90L * 24 * 3600)
        val seconds = minOf(maxSeconds, 180L * 24 * 3600) - 300
        val validUntil = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(seconds).format(EB_DATE)
        val resp = api().startAuth(
            AuthRequest(
                access = Access(validUntil),
                aspsp = AspspRef(bank.name, bank.country),
                state = authState,
                redirectUrl = s.redirectUrl,
            )
        )
        update { it.copy(pendingAuthState = authState, pendingBank = AspspRef(bank.name, bank.country)) }
        return resp.url
    }

    /** Takes the full redirect URL (…?code=…&state=…) and adds the bank connection. */
    suspend fun completeAuth(callbackUrl: String) {
        val uri = Uri.parse(callbackUrl.trim())
        uri.getQueryParameter("error")?.let { err ->
            update { it.copy(pendingAuthState = null) }
            error("Bank login failed: $err ${uri.getQueryParameter("error_description").orEmpty()}")
        }
        val code = uri.getQueryParameter("code") ?: error("No 'code' found in that URL")
        val returnedState = uri.getQueryParameter("state")
        val s = current()
        if (s.pendingAuthState != null && returnedState != null && returnedState != s.pendingAuthState) {
            error("State mismatch – start the bank connection again")
        }

        val session = api().createSession(code)
        val bankName = session.aspsp?.name ?: s.pendingBank?.name ?: "Bank"
        val accounts = session.accounts.mapNotNull { a ->
            val uid = a.uid ?: return@mapNotNull null
            val iban = a.accountId?.iban
            StoredAccount(
                uid = uid,
                name = a.name ?: a.product ?: iban?.let { "…" + it.takeLast(4) } ?: "Account",
                iban = iban,
                currency = a.currency,
                bank = bankName,
            )
        }
        if (accounts.isEmpty()) error("The bank returned no accounts for this session")

        val conn = Connection(
            sessionId = session.sessionId,
            bankName = bankName,
            country = session.aspsp?.country ?: s.pendingBank?.country.orEmpty(),
            validUntil = session.access?.validUntil,
            accounts = accounts,
        )
        update {
            it.copy(
                // reconnecting the same bank replaces the old (expired) connection
                connections = it.connections.filterNot { c -> c.bankName.equals(bankName, true) } + conn,
                pendingAuthState = null,
                pendingBank = null,
                lastError = null,
            )
        }
        refreshBalances()
        // Right after logging in, banks allow a longer look back: ask once for 6 months.
        syncTransactions(force = true, extendedSession = session.sessionId)
    }

    // ---------- balances ----------

    /** Balances for every account in every bank. Returns true if all succeeded. */
    suspend fun refreshBalances(): Boolean = refreshLock.withLock {
        val s = current()
        if (!s.isConnected) return false
        val api = try { api() } catch (e: Exception) {
            update { it.copy(lastError = e.message) }
            return false
        }

        // All accounts in parallel: the wait is the slowest bank, not the sum of all of them.
        val results = coroutineScope {
            s.connections.flatMap { conn -> conn.accounts.map { acc -> conn to acc } }.map { (conn, acc) ->
                async {
                    try {
                        val b = api.balances(acc.uid).balances.pickBest()
                        Triple(conn.sessionId, b?.let { StoredBalance(acc.uid, it.balanceAmount.amount, it.balanceAmount.currency, it.balanceType) }, null as String?)
                    } catch (e: Exception) {
                        // keep the last known value for this account
                        Triple(conn.sessionId, s.balances.firstOrNull { it.uid == acc.uid }, friendly(e) + if (sessionEnded(e)) SESSION_ENDED else "")
                    }
                }
            }.awaitAll()
        }
        val fresh = results.mapNotNull { it.second }
        val errors = mutableMapOf<String, String>() // sessionId -> first error
        results.forEach { (sid, _, err) -> if (err != null) errors.putIfAbsent(sid, err) }
        val firstError = errors.values.firstOrNull()?.removeSuffix(SESSION_ENDED)
        update {
            it.copy(
                balances = fresh,
                // Only a connection the bank really ended gets an error (and the Reconnect button);
                // network drops just show as a temporary note and clear on the next refresh.
                connections = it.connections.map { c ->
                    c.copy(lastError = errors[c.sessionId]?.takeIf { e -> e.endsWith(SESSION_ENDED) }?.removeSuffix(SESSION_ENDED))
                },
                lastUpdated = if (firstError == null) System.currentTimeMillis() else it.lastUpdated,
                lastError = firstError,
            )
        }
        firstError == null
    }

    // ---------- transactions ----------

    /**
     * Pulls new transactions for every account. First sync gets the last 90 days; afterwards the
     * current month is re-fetched (pending items change). History older than that is kept.
     * Background syncs are throttled to roughly twice a day to stay under PSD2 limits.
     */
    /**
     * @param force sync now (manual refresh in the app)
     * @param minAgeMs skip if the last sync is younger than this (background: 11 h; widget button: 10 min,
     *   so repeated taps don't use up the bank's daily request limit)
     */
    suspend fun syncTransactions(
        force: Boolean = false,
        extendedSession: String? = null,
        minAgeMs: Long = 11 * 3600_000L,
    ): Boolean = txLock.withLock {
        val s = current()
        if (!s.isConnected) return false
        val now = System.currentTimeMillis()
        val fullResync = s.txSchema < TX_SCHEMA
        if (!force && !fullResync && s.lastTxSync != null && now - s.lastTxSync < minAgeMs) return true
        val api = try { api() } catch (e: Exception) { return false }

        val historyUpdates = java.util.concurrent.ConcurrentHashMap<String, String>()
        val outcomes = coroutineScope { s.connections.flatMap { conn -> conn.accounts.map { acc -> conn to acc } }.map { (conn, acc) -> async {
            try {
                val latest = if (fullResync) null else transactions.latestDate(acc.key)
                // First download: last 90 days. Refreshes: the current month (from the 1st), or from
                // a week before the newest one we have if that's earlier (so nothing is skipped after
                // a break). Never more than 90 days back. Older transactions stay stored.
                val today = LocalDate.now()
                val limit = today.minusDays(89)
                val extended = conn.sessionId == extendedSession
                val from = if (extended) today.minusMonths(6) else if (latest == null) limit else {
                    val monthStart = today.withDayOfMonth(1)
                    val sinceLatest = LocalDate.parse(latest).minusDays(7)
                    val earlier = if (sinceLatest.isBefore(monthStart)) sinceLatest else monthStart
                    if (earlier.isBefore(limit)) limit else earlier
                }
                val strategy = "default"
                suspend fun download(dateFrom: LocalDate, strat: String): List<StoredTx> {
                    val out = mutableListOf<StoredTx>()
                    var key: String? = null
                    var pages = 0
                    do {
                        val resp = api.transactions(acc.uid, dateFrom.toString(), key, strat)
                        resp.transactions.mapNotNullTo(out) { it.toStored(acc) }
                        key = resp.continuationKey
                        pages++
                    } while (key != null && pages < 40)
                    return out
                }
                var usedFrom = from
                val fetched = try {
                    download(from, strategy)
                } catch (e: EnableBankingException) {
                    // Bank refused 6 months: fall back to the usual 90 days.
                    if (extended && e.code in 400..499) { usedFrom = limit; download(limit, strategy) } else throw e
                }
                // Only the downloaded period is replaced; everything older is kept as history.
                transactions.replaceFrom(acc.key, usedFrom.toString(), fetched)
                historyUpdates[acc.key] = usedFrom.toString()
                null
            } catch (e: Exception) {
                "Transactions (${acc.bank}): ${friendly(e)}"
            }
        } }.awaitAll() }
        val firstTxError = outcomes.firstOrNull { it != null }
        val ok = firstTxError == null
        if (!ok) update { st -> st.copy(lastError = firstTxError) }
        if (historyUpdates.isNotEmpty()) update { st ->
            st.copy(historyFrom = st.historyFrom + historyUpdates.mapValues { (k, v) ->
                st.historyFrom[k]?.takeIf { it < v } ?: v
            })
        }
        if (ok) update { it.copy(lastTxSync = now, txSchema = TX_SCHEMA) }
        runCatching { checkBudgets() }
        ok
    }

    private fun Transaction.toStored(acc: StoredAccount): StoredTx? {
        if (status == "CNCL" || status == "RJCT") return null
        val raw = amount.amount.toBigDecimalOrNull() ?: return null
        val abs = raw.abs()
        val signed = when (creditDebit) {
            "DBIT" -> abs.negate()
            "CRDT" -> abs
            else -> raw
        }
        val date = bookingDate ?: transactionDate ?: valueDate ?: return null
        val out = signed < BigDecimal.ZERO
        val counterparty = (if (out) creditor?.name else debtor?.name)?.trim()?.takeIf { it.isNotEmpty() }
        val description = (remittance.orEmpty().joinToString(" ").trim().takeIf { it.isNotEmpty() } ?: note)
        // Banks can reuse one reference for several entries (e.g. a loan's principal, interest and
        // extra payments all carry the contract number), so the ID always includes the content too.
        val content = sha1("$date|$signed|${amount.currency}|$counterparty|$description|${bankCode?.code}")
        val id = listOfNotNull(transactionId, entryReference, content).joinToString("|")
        return StoredTx(
            id = "${acc.key}|$id",
            accountKey = acc.key,
            date = date.take(10),
            amount = signed.toPlainString(),
            currency = amount.currency,
            counterparty = counterparty,
            description = description,
            mcc = mcc,
            bankCode = listOfNotNull(bankCode?.description, bankCode?.code, bankCode?.subCode).joinToString(" / ").ifBlank { null },
            pending = status == "PDNG" || status == "HOLD",
            status = status,
            bookingDate = bookingDate,
            valueDate = valueDate,
            transactionDate = transactionDate,
            counterpartyIban = (if (out) creditorAccount else debtorAccount)?.let { it.iban ?: it.other?.identification },
            reference = referenceNumber ?: entryReference,
            bankTxId = transactionId,
            note = note,
        )
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Balances + (throttled) transactions. Used by the background worker. */
    suspend fun refreshAll(): Boolean {
        val a = refreshBalances()
        val b = syncTransactions(force = false)
        return a && b
    }

    // ---------- settings ----------

    suspend fun setWidgetAccount(uid: String?) = update { it.copy(widgetAccountUid = uid) }

    /** Widget arrows: page through Total → each account → back to Total. */
    suspend fun cycleWidget(step: Int) = update { s ->
        val pages = s.widgetPages
        val i = pages.indexOf(s.widgetAccountUid).coerceAtLeast(0)
        s.copy(widgetAccountUid = pages[(i + step).mod(pages.size)])
    }

    suspend fun setOnWidget(accountKey: String, show: Boolean) = update {
        it.copy(widgetHiddenKeys = if (show) it.widgetHiddenKeys - accountKey else it.widgetHiddenKeys + accountKey)
    }

    suspend fun setWidgetShowTotal(show: Boolean) = update { it.copy(widgetShowTotal = show) }

    suspend fun setNickname(accountKey: String, name: String) = update {
        val trimmed = name.trim()
        it.copy(accountNicknames = if (trimmed.isEmpty()) it.accountNicknames - accountKey else it.accountNicknames + (accountKey to trimmed))
    }

    suspend fun setHideAmounts(hide: Boolean) = update { it.copy(hideAmountsInWidget = hide) }

    suspend fun setCountTransfers(count: Boolean) = update { it.copy(countTransfersAsSpending = count) }

    suspend fun setCategory(tx: StoredTx, category: Category) = update {
        it.copy(categoryOverrides = it.categoryOverrides + (Categorizer.merchantKey(tx) to category.name))
    }

    /** Removes one bank. Its transaction history is kept. */
    suspend fun disconnect(sessionId: String) {
        runCatching { api().deleteSession(sessionId) }
        update { s ->
            val gone = s.connections.firstOrNull { it.sessionId == sessionId }?.accounts?.map { it.uid }.orEmpty()
            s.copy(
                connections = s.connections.filterNot { it.sessionId == sessionId },
                balances = s.balances.filterNot { it.uid in gone },
                widgetAccountUid = s.widgetAccountUid?.takeUnless { it in gone },
                lastError = null,
            )
        }
    }

    // ---------- categories, budgets ----------

    data class Categorized(val txs: List<StoredTx>, val cats: Map<String, Category>)
    private data class CatInputs(val overrides: Map<String, String>, val accounts: List<StoredAccount>)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun categorizeNow(all: List<StoredTx>, overrides: Map<String, String>, accounts: List<StoredAccount>) =
        Categorizer.categorizeAll(
            txs = all,
            overrides = overrides,
            ownIbans = accounts.mapNotNull { it.iban }.toSet(),
            bankOfAccount = accounts.associate { it.key to it.bank },
        )

    /** All transactions with their categories, recomputed in the background only when needed. */
    val categorized: StateFlow<Categorized?> =
        combine(
            transactions.all,
            state.map { CatInputs(it.categoryOverrides, it.allAccounts) }.distinctUntilChanged(),
        ) { all, inp -> all?.let { Categorized(it, categorizeNow(it, inp.overrides, inp.accounts)) } }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, null)

    /** Set (amount) or remove (null / 0) a monthly budget. key = Category.name or Analytics.TOTAL. */
    suspend fun setBudget(key: String, amount: BigDecimal?) {
        update {
            val b = if (amount == null || amount.signum() <= 0) it.budgets - key else it.budgets + (key to amount.toPlainString())
            // forget warnings already sent for this budget this month, so a new limit can warn again
            val month = java.time.YearMonth.now().toString()
            it.copy(budgets = b, budgetAlerts = it.budgetAlerts - "$month|$key")
        }
        checkBudgets()
    }

    /** Sends a notification the first time each budget passes 50%, 80% and 100% in a month. */
    suspend fun checkBudgets() {
        val s = current()
        if (s.budgets.isEmpty()) return
        val all = transactions.load()
        val cats = categorizeNow(all, s.categoryOverrides, s.allAccounts)
        val month = java.time.YearMonth.now()
        val currency = Analytics.mainCurrency(all)
        val daysLeft = month.lengthOfMonth() - java.time.LocalDate.now().dayOfMonth
        val sent = mutableMapOf<String, Int>()
        for (b in Analytics.budgetStatuses(s, all, cats, month)) {
            val key = "$month|${b.key}"
            if (b.level <= (s.budgetAlerts[key] ?: 0)) continue
            val spent = formatMoney(b.spent, currency)
            val limit = formatMoney(b.limit, currency)
            val (title, text) = when (b.level) {
                100 -> "${b.label} budget reached" to "You've spent $spent of your $limit ${b.label.lowercase()} budget this month."
                80 -> "80% of ${b.label.lowercase()} budget used" to "$spent of $limit spent, $daysLeft days left this month."
                else -> "Half of ${b.label.lowercase()} budget used" to "$spent of $limit spent so far this month."
            }
            Notifier.budget(context, key.hashCode(), title, text)
            sent[key] = b.level
        }
        if (sent.isNotEmpty()) update { st ->
            st.copy(budgetAlerts = st.budgetAlerts.filterKeys { it.startsWith(month.toString()) } + sent)
        }
    }

    /** The bank closed/expired the session: only a new login fixes it. */
    private fun sessionEnded(e: Exception): Boolean =
        e is EnableBankingException && (e.code == 401 || e.code == 403) &&
            listOf("expired", "revoked", "closed", "invalid_session").any { e.message.orEmpty().contains(it, true) }

    private fun friendly(e: Exception): String = when {
        e is java.io.IOException ->
            "Couldn't reach the bank (the connection dropped). It will try again on the next refresh — no need to reconnect."
        e is EnableBankingException && (e.code == 401 || e.code == 403) -> {
            val detail = e.message.orEmpty().substringAfter(": ", "").take(200)
            if (listOf("expired", "revoked", "closed", "invalid_session").any { detail.contains(it, true) })
                "The bank ended this connection. Tap Reconnect. ($detail)"
            else "The bank refused the request (HTTP ${e.code}): $detail"
        }
        e is EnableBankingException && e.code == 429 ->
            "The bank's daily limit for background refreshes was hit. Try again later."
        else -> e.message ?: e.toString()
    }

    companion object {
        /** 3: transaction IDs include content (entries sharing a reference were merged before). */
        private const val TX_SCHEMA = 3
        private const val SESSION_ENDED = "\u0000ended"
        private val EB_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxx")
    }
}
