package dev.myhub.banking

import java.math.BigDecimal

enum class Category(val label: String) {
    GROCERIES("Groceries"),
    CONVENIENCE("24/7 shop"),
    RESTAURANTS("Restaurants & cafés"),
    DELIVERY("Food delivery"),
    TRANSPORT("Transport & fuel"),
    SHOPPING("Shopping"),
    BILLS("Bills & utilities"),
    LOANS("Loans & credit"),
    SUBSCRIPTIONS("Subscriptions"),
    ENTERTAINMENT("Entertainment & games"),
    HEALTH("Health & beauty"),
    TRAVEL("Travel"),
    CASH("Cash"),
    FEES("Fees"),
    PEOPLE("Sent to people"),
    TRANSFERS("Transfers between my accounts"),
    INCOME("Income"),
    OTHER("Other"),
}

/**
 * Rule-based categoriser:
 *  1. your own corrections (by merchant)
 *  2. merchant keywords (tuned for Bulgaria + common online services)
 *  3. card merchant category code (MCC)
 *  4. money in → Income, otherwise Other
 */
object Categorizer {

    /** UBB card payments: "CARD TRANSACTION - P8007822-55747930-694840-20261124MD TREID" → "MD TREID". */
    private val UBB_CARD = Regex("CARD TRANSACTION\\s*-\\s*[^-\\s]+-\\d+-\\d+-\\d{8}\\s*(.+)", RegexOption.IGNORE_CASE)

    /** Best guess at the shop / person name. */
    fun merchantName(tx: StoredTx): String? =
        tx.counterparty?.trim()?.takeIf { it.isNotEmpty() }
            ?: tx.description?.let { d -> UBB_CARD.find(d)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } }

    /** What to show as the title of a transaction. */
    fun title(tx: StoredTx): String = merchantName(tx) ?: tx.description?.takeIf { it.isNotBlank() } ?: "Transaction"

    private val LEGAL_SUFFIX = Regex("\\b(EOOD|OOD|EAD|AD|LTD|LLC|GMBH|GROUP|ЕООД|ООД|ЕАД|АД)\\b")

    /** Normalised merchant name, so "MD TREID" (UBB) and "Md Treid Group Eood" (Revolut) match. */
    fun merchantKey(tx: StoredTx): String {
        val raw = merchantName(tx) ?: tx.description.orEmpty()
        return raw.uppercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\d{4,}"), " ") // drop card numbers / references
            .replace(LEGAL_SUFFIX, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(32)
    }

    /** Your correction for this merchant. UBB cuts names to 8 letters, so also match on that prefix. */
    fun overrideFor(tx: StoredTx, overrides: Map<String, String>): Category? {
        if (overrides.isEmpty()) return null
        val key = merchantKey(tx)
        val name = overrides[key] ?: run {
            val short = key.replace(" ", "").take(8)
            if (short.length < 5) null
            else overrides.entries.firstOrNull { it.key.replace(" ", "").take(8) == short }?.value
        }
        return name?.let { n -> Category.entries.firstOrNull { it.name == n } }
    }

    fun categorize(tx: StoredTx, overrides: Map<String, String>): Category {
        if (isLoanPayment(tx)) return Category.LOANS
        overrideFor(tx, overrides)?.let { return it }

        val text = listOfNotNull(merchantName(tx), tx.counterparty, tx.description, tx.bankCode).joinToString(" ").uppercase()
        val isIncome = (tx.amount.toBigDecimalOrNull() ?: BigDecimal.ZERO) > BigDecimal.ZERO

        // Card payments (they carry a merchant category code) are purchases, never transfers.
        if (!isCardPayment(tx) && TRANSFER_PATTERNS.any { it.containsMatchIn(text) }) return Category.TRANSFERS
        if (!isIncome) {
            for ((cat, words) in KEYWORDS) if (words.any { text.contains(it) }) return cat
            tx.mcc?.toIntOrNull()?.let { mcc -> fromMcc(mcc)?.let { return it } }
        }
        // Money sent to a person by bank transfer (e.g. Revolut "To Asen Y")
        if (!isIncome && !isCardPayment(tx) &&
            (tx.bankCode?.contains("TRANSFER", true) == true ||
                tx.description?.trim()?.startsWith("To ", true) == true ||
                tx.description?.contains("OUTGOING TRANSFER", true) == true ||
                tx.description?.contains("ИЗХОДЯЩ ПРЕВОД", true) == true)
        ) return Category.PEOPLE
        return if (isIncome) Category.INCOME else Category.OTHER
    }

    /**
     * Categorises a whole list at once so transfers between your own accounts can be spotted:
     *  - money out of one account + the same amount into another of your accounts within 3 days
     *  - payments to/from one of your own IBANs
     * Your own per-merchant corrections still win.
     */
    fun categorizeAll(
        txs: List<StoredTx>,
        overrides: Map<String, String>,
        ownIbans: Set<String>,
        bankOfAccount: Map<String, String>,
    ): Map<String, Category> {
        val own = ownIbans.map { it.replace(" ", "").uppercase() }.toSet()
        val transferIds = HashSet<String>()

        // card payments and loan payments never count as transfers
        val candidates = txs.filterNot { isCardPayment(it) || isLoanPayment(it) }
        for (tx in candidates) {
            val iban = tx.counterpartyIban?.replace(" ", "")?.uppercase()
            if (iban != null && iban in own) transferIds += tx.id
        }

        // Pair matching: same currency, opposite amounts, different accounts, ≤ 3 days apart.
        val byAmount = candidates.groupBy { it.currency + "|" + (it.amount.toBigDecimalOrNull()?.abs()?.stripTrailingZeros()?.toPlainString() ?: "") }
        val used = HashSet<String>()
        for ((_, group) in byAmount) {
            if (group.size < 2) continue
            val outs = group.filter { it.amount.startsWith("-") }.sortedBy { it.date }
            val ins = group.filterNot { it.amount.startsWith("-") }.sortedBy { it.date }
            for (o in outs) {
                if (o.id in used) continue
                val od = runCatching { java.time.LocalDate.parse(o.date) }.getOrNull() ?: continue
                val match = ins.firstOrNull { i ->
                    i.id !in used && i.accountKey != o.accountKey &&
                        runCatching { kotlin.math.abs(java.time.LocalDate.parse(i.date).toEpochDay() - od.toEpochDay()) <= 3 }
                            .getOrDefault(false)
                } ?: continue
                used += o.id; used += match.id
                transferIds += o.id; transferIds += match.id
            }
        }

        return txs.associate { tx ->
            val cat = when {
                isLoanPayment(tx) -> Category.LOANS
                else -> overrideFor(tx, overrides)
                    ?: if (tx.id in transferIds) Category.TRANSFERS else categorize(tx, emptyMap())
            }
            tx.id to cat
        }
    }

    private val CARD_HINT = Regex("(^|[^\\p{L}])(CARD|POS|ПОС|КАРТ[А-Я]*|DEBIT CARD|CARD PAYMENT|ПЛАЩАНЕ С КАРТА)([^\\p{L}]|$)")

    /** Card purchases: have a merchant category code, or the bank marks them as card/POS. */
    fun isCardPayment(tx: StoredTx): Boolean =
        !tx.mcc.isNullOrBlank() ||
            CARD_HINT.containsMatchIn(listOfNotNull(tx.bankCode, tx.description).joinToString(" ").uppercase())

    /** Loan / credit payments. These win over remembered choices and transfer matching. */
    fun isLoanPayment(tx: StoredTx): Boolean {
        val text = listOfNotNull(merchantName(tx), tx.counterparty, tx.description, tx.bankCode, tx.note)
            .joinToString(" ").uppercase()
        return LOAN_WORDS.any { text.contains(it) }
    }

    private val LOAN_WORDS = listOf(
        "КРЕДИТ", "ПОГАСЯВАНЕ", "ГЛАВНИЦА", "ЛИХВА", "ДОПЪЛНИТЕЛНО ПЛАЩАНЕ", "ВНОСКА ПО", "ЛИЗИНГ", "ИПОТЕК",
        "LOAN", "REPAYMENT", "INSTALMENT", "INSTALLMENT", "LEASING", "MORTGAGE",
    )

    private val TRANSFER_PATTERNS: List<Regex> by lazy {
        TRANSFER_WORDS.map { w -> Regex("(^|[^\\p{L}\\p{N}])" + Regex.escape(w) + "($|[^\\p{L}\\p{N}])") }
    }

    private val TRANSFER_WORDS = listOf(
        "TOP-UP", "TOP UP", "TOPUP", "EXCHANGED TO", "EXCHANGE TO", "TO POCKET", "FROM POCKET",
        "TRANSFER TO", "TRANSFER FROM", "ПРЕВОД МЕЖДУ", "СОБСТВЕНИ СМЕТКИ", "SAVINGS VAULT", "VAULT",
        "MONEY ADDED", "TO EUR", "TO BGN", "TO USD", "СОБСТВЕНА СМЕТКА",
        // Revolut moves between Main / Joint / Flexible Cash Funds
        "FLEXIBLE CASH", "CASH FUNDS", "FLEXIBLE ACCOUNT", "JOINT ACCOUNT", "TO JOINT", "FROM JOINT",
        "TO MAIN", "FROM MAIN", "TO PERSONAL", "FROM PERSONAL",
    )

    private val KEYWORDS: List<Pair<Category, List<String>>> = listOf(
        // first, so loan repayments never end up as "Sent to people"
        Category.LOANS to listOf(
            "КРЕДИТ", "ПОГАСЯВАНЕ", "ГЛАВНИЦА", "ЛИХВА", "ДОПЪЛНИТЕЛНО ПЛАЩАНЕ", "ВНОСКА ПО", "ВНОСКА КРЕДИТ", "ЛИЗИНГ", "LOAN", "REPAYMENT",
            "INSTALMENT", "INSTALLMENT", "LEASING", "CREDIT REPAYMENT", "CREDIT INSTAL", "MORTGAGE", "ИПОТЕК",
        ),
        Category.DELIVERY to listOf("GLOVO", "WOLT", "FOODPANDA", "TAKEAWAY", "BOLT FOOD", "DONE BG", "UBER EATS"),
        // Night / non-stop shops: drinks, cigarettes, snacks
        Category.CONVENIENCE to listOf(
            "MD TREID", "MD TRADE", "NONSTOP", "NON STOP", "NON-STOP", "НОНСТОП", "НОН СТОП", "ДЕНОНОЩ", "24/7", "24 7", "24-7",
            "24 CHASA", "24 ЧАСА", "SHOP&GO", "LAFKA", "ЛАФКА", "INMEDIO", "TABAC", "ТАБАК", "ТЮТЮН", "CIGAR",
        ),
        Category.GROCERIES to listOf(
            "LIDL", "KAUFLAND", "BILLA", "FANTASTICO", "ФАНТАСТИКО", "T MARKET", "Т МАРКЕТ", "CBA", "METRO CASH",
            "HIT HIPE", "HIT HYPER", "ХИТ ХИПЕР", "MINI MAR", "MINIMAR", "МИНИ МАРКЕТ", "MAGAZIN", "МАГАЗИН", "CARREFOUR", "PENNY", "LEBAG", "ЛЕБАГ", "ЛИДЛ", "КАУФЛАНД", "БИЛА", "ABC MARKET", "MAXI",
        ),
        Category.TRANSPORT to listOf(
            "SHELL", "OMV", "LUKOIL", "ЛУКОЙЛ", "EKO ", "PETROL", "ПЕТРОЛ", "RAPID", "BOLT", "UBER", "YELLOW",
            "CITYGATE", "SOFIA URBAN", "ЦЕНТЪР ЗА ГРАДСКА", "METROPOLITEN", "МЕТРОПОЛИТЕН", "BDZ", "БДЖ", "PARKING", "ПАРКИНГ",
            "VIGNETTE", "ВИНЕТКА", "BGTOLL", "SPARK", "CITYBEE", "TELEPARK",
        ),
        Category.SUBSCRIPTIONS to listOf(
            "NETFLIX", "SPOTIFY", "YOUTUBE", "APPLE.COM", "ICLOUD", "GOOGLE ONE", "GOOGLE STORAGE", "DISNEY",
            "HBO", "MAX.COM", "AMAZON PRIME", "PRIME VIDEO", "OPENAI", "CHATGPT", "ANTHROPIC", "CLAUDE.AI",
            "MICROSOFT 365", "ADOBE", "DROPBOX", "PATREON", "TWITCH", "DISCORD", "NITRO",
        ),
        Category.ENTERTAINMENT to listOf(
            "XSOLLA", "PATHOFEXILE", "MOX GAMI", "MOX GAMING", "STEAM", "PLAYSTATION", "XBOX", "NINTENDO", "EPIC GAMES", "RIOT", "BLIZZARD", "BATTLE NET",
            "GRINDING GEAR", "PATH OF EXILE", "EA ", "UBISOFT", "CINEMA", "CINEMAX", "КИНО", "ARENA",
            "TICKETSTATION", "EPAYGO", "EVENTIM", "WIZARDS",
        ),
        Category.BILLS to listOf(
            "A1 BULGARIA", "A1 БЪЛГАРИЯ", "VIVACOM", "ВИВАКОМ", "YETTEL", "ЙЕТЕЛ", "ELECTROHOLD", "ЕЛЕКТРОХОЛД",
            "CEZ", "ЧЕЗ", "EVN", "ENERGO-PRO", "ЕНЕРГО", "СОФИЙСКА ВОДА", "SOFIYSKA VODA", "ТОПЛОФИКАЦИЯ",
            "TOPLOFIKACIA", "BULSATCOM", "MINISTRY", "E-GOVERNANCE", "EGOV", "ЕГОВ", "EPAY", "EASYPAY", "ИЗИПЕЙ", "ТЕХЕМ", "TECHEM", "ДАНЪК",
        ),
        Category.HEALTH to listOf(
            "SOPHARMACY", "СОФАРМАСИ", "APTEKA", "АПТЕКА", "PHARMACY", "SUBRA", "МАРЕШКИ", "DM DROGERIE", "LILLY",
            "ЛИЛИ", "DOUGLAS", "ЛАБОРАТОРИЯ", "CIBALAB", "СИБЛАБ", "MEDICAL", "ДЕНТАЛ", "DENTAL", "FITNESS",
            "PULSE", "GYM",
        ),
        Category.TRAVEL to listOf("BOOKING.COM", "AIRBNB", "RYANAIR", "WIZZ", "BULGARIA AIR", "HOTEL", "ХОТЕЛ", "AIRPORT"),
        Category.SHOPPING to listOf(
            "REPEAT", "RESERVED", "MINISO", "LAGARDER", "RELAY", "INMEDIO", "TABACO", "MOEMAX", "MÖMAX", "MOMAX", "ZOO DINO", "DINO ZOO", "TABAKO", "ТАБАКО",
            "ECONT", "ЕКОНТ", "BOX NOW", "BOXNOW", "SPEEDY", "СПИДИ",
            "EMAG", "ЕМАГ", "AMAZON", "ALIEXPRESS", "TEMU", "SHEIN", "H&M", "H M ", "ZARA", "IKEA", "JYSK",
            "TECHNOPOLIS", "ТЕХНОПОЛИС", "TECHNOMARKET", "ТЕХНОМАРКЕТ", "DECATHLON", "PEPCO", "JUMBO", "ДЖУМБО",
            "PRAKTIKER", "MR BRICOLAGE", "ОЗОН", "OZONE", "ARDES", "АРДЕС", "SPORT DEPOT", "ORANGE CENTER",
        ),
        Category.RESTAURANTS to listOf(
            "RESTAURANT", "РЕСТОРАНТ", "CAFE", "КАФЕ", "COFFEE", "STARBUCKS", "COSTA", "MCDONALD", "KFC",
            "ALADIN", "АЛАДИН", "BAB TUMA", "THE MEAT", "BREWFORIA", "PANINI", "ETNIK", "BURGER", "PIZZA", "ПИЦА", "HAPPY", "ХЕПИ", "DOMINO", "BAR ", "БАР ", "BAKERY", "ПЕКАРНА", "DONER", "ДЮНЕР",
        ),
        Category.CASH to listOf("ATM", "БАНКОМАТ", "CASH WITHDRAWAL", "ТЕГЛЕНЕ"),
        Category.FEES to listOf("MAINTENANCE CHARGE", "FEE", "ТАКСА", "КОМИСИОНН", "COMMISSION", "МЕСЕЧНА ПОДДРЪЖКА"),
    )

    private fun fromMcc(m: Int): Category? = when (m) {
        5411, 5422, 5441, 5451, 5462, 5499, 5300 -> Category.GROCERIES
        5812, 5813, 5814 -> Category.RESTAURANTS
        4111, 4112, 4121, 4131, 4784, 4789, 5541, 5542, 5172, 7523, 7512, 5533, 7538 -> Category.TRANSPORT
        in 3000..3350, 4511, 4411, 4722, 7011, 7012, 7032, 7033 -> Category.TRAVEL
        in 3351..3500 -> Category.TRANSPORT // car rental
        in 3501..3999 -> Category.TRAVEL // hotels
        4812, 4814, 4816, 4899, 4900, 9311, 9399 -> Category.BILLS
        5815, 5817, 5818, 5968, 7372 -> Category.SUBSCRIPTIONS
        5816, 7832, 7841, 7922, 7929, 7991, 7993, 7994, 7996, 7999 -> Category.ENTERTAINMENT
        5912, 5977, 7230, 7297, 7298, 7941, 7997, in 8011..8099 -> Category.HEALTH
        6010, 6011 -> Category.CASH
        6012, 6051, 6211, 6540, 4829 -> Category.TRANSFERS
        in 5200..5299, 5310, 5311, 5331, in 5600..5699, 5712, 5719, 5722, 5732, 5734, 5735, 5940, 5941,
        5942, 5943, 5945, 5947, 5964, 5999 -> Category.SHOPPING
        else -> null
    }
}
