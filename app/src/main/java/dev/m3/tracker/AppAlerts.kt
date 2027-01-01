package dev.m3.tracker

/** Where an alert came from. One payment can be reported once by each of these. */
internal enum class AlertSource(val label: String, val prefix: String, val appPackage: String? = null, val appName: String = "") {
    SMS("Kotak UPI SMS", ""),
    KOTAK811("Kotak811 notification", "app:811:", "com.kotak811mobilebankingapp.instantsavingsupiscanandpayrecharge", "Kotak811"),
    GOOGLE_PAY("Google Pay notification", "app:gpay:", "com.google.android.apps.nbu.paisa.user", "Google Pay"),
    /** Typed into quick add. Always a payment of its own, but a later alert can belong to it. */
    HAND("Added in M³", "app:hand:"),
    M3_PAY("Paid from M³", "app:pay:");

    companion object {
        fun ofKey(key: String): AlertSource = entries.firstOrNull { it != SMS && key.startsWith(it.prefix) } ?: SMS
        fun ofPackage(name: String): AlertSource? = entries.firstOrNull { it.appPackage == name }
    }
}

/**
 * Reads payment notifications from Kotak811 and Google Pay. Their wording is not documented, so this accepts several
 * phrasings but needs an amount, a finished payment, and either a payee or an account.
 */
internal object AppAlertParser {
    private const val TITLES = """Dr|Mr|Ms|Mrs|St|Sri|Shri|Smt|M/s"""
    private val money = Regex(KotakParser.MONEY, RegexOption.IGNORE_CASE)
    private val otp = Regex("""\b(?:otp|one[- ]time password|cvv)\b""", RegexOption.IGNORE_CASE)
    private val rejected = Regex(
        """\b(?:fail(?:ed|ure)?|declined|unsuccessful|not\s+(?:successful|completed|processed)|pending|processing|request(?:ed|s|ing)?|""" +
            """remind(?:er|ing)?|due|overdue|upcoming|scheduled|will\s+(?:not\s+)?be|mandate\s+(?:created|registered|set)|""" +
            """cashback|rewards?|offers?|win|won|voucher|coupon|scratch|up\s?to|earn|loan|apply|eligible|pre-?approved|""" +
            """refer|pay\s+now|get\s+(?:a|an|up|rs|inr|₹))""" + """(?!\w)""",
        RegexOption.IGNORE_CASE,
    )
    /** Totals over a period, such as Kotak811's "Your December report is ready", are not a payment. */
    private val summary = Regex(
        """\b(?:report|statement|summary|recap)\s+(?:is|for|of)\b|""" +
            """\b(?:daily|weekly|monthly|quarterly|yearly|annual|spends?|spending)\s+(?:report|statement|summary|recap|insights?)\b|""" +
            """\b(?:this|last|past)\s+(?:week|month|quarter|year)\b|\bso\s+far\b|\btotal\s+(?:spends?|spending|spent|credits?|debits?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val toOwner = Regex(
        """\b(?:paid|sent|transferred)\s+(?:${KotakParser.MONEY}\s+)?(?:to\s+)?(?:you|your\s+(?:a/?c|account|acct|bank|kotak\w*))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val moneyIn = Regex("""\b(?:credited|received(?!\s+by)|deposited|added\s+to\s+your)\b""", RegexOption.IGNORE_CASE)
    private val moneyOut = Regex("""\b(?:debited|paid|sent|transferred|spent|withdrawn)\b""", RegexOption.IGNORE_CASE)
    private val payment = Regex("""\bpayment\s+of\b""", RegexOption.IGNORE_CASE)
    private val account = Regex("""\b(?:a/?c|acct|account)\b""", RegexOption.IGNORE_CASE)
    private val payer = Regex(
        """^(.{1,80}?)\s+(?:has\s+|just\s+)?(?:paid|sent|transferred)\s+(?:${KotakParser.MONEY}\s+to\s+)?your?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val paidYou = Regex("""^(?:has\s+)?(?:paid|sent)\s+you\b""", RegexOption.IGNORE_CASE)
    private const val NAME_END =
        """(?=\s+(?:on|via|using|with|ref|reference|utr|rrn|upi|avl|available|is|was|has|successful(?:ly)?|from|for|towards|""" +
            """at\s+\d|in\s+your|to\s+(?:you|your|a/?c|account))\b|\s*[;,!|(&]|(?<!\b(?:$TITLES))\.(?:\s|$)|\s*$)"""
    private val payee = Regex("""(?<!\b(?:tap|click|swipe|here|press)\s)\b(?:to|towards|at)\s+(.+?)$NAME_END""", RegexOption.IGNORE_CASE)
    private val from = Regex("""\bfrom\s+(.+?)$NAME_END""", RegexOption.IGNORE_CASE)
    private val notAName = Regex(
        """^(?:you|your|a/?c|acct|account|kotak\s*(?:811|(?:mahindra\s+)?bank)|bank\s+a/?c|₹|rs\b|inr\b|\d|""" +
            """view|check|see|know|open|track|report|complete|avoid|block|call|dispute|the\s+app)""",
        RegexOption.IGNORE_CASE,
    )
    private val transactionId = Regex(
        """\b(?:transaction|txn)\s*(?:id|no\.?|number)\s*[:#-]?\s*(\d{12})(?!\d)""", RegexOption.IGNORE_CASE,
    )

    fun parse(title: String, body: String): KotakPayment? {
        val heading = tidy(title)
        val message = tidy(body)
        val text = join(heading, message)
        if (otp.containsMatchIn(text) || rejected.containsMatchIn(text) || summary.containsMatchIn(text)) return null
        val amounts = money.findAll(text).filterNot { isBalance(text, it.range.first) }.toList()
        val amount = amounts.firstOrNull() ?: return null
        val paise = parsePaise(amount.groupValues[1]) ?: return null

        val credit = moneyIn.find(text)?.range?.first
        val debit = moneyOut.find(text)?.range?.first
        // One payment can be debited here and credited there, but not with two different amounts.
        if (credit != null && debit != null && amounts.distinctBy { parsePaise(it.groupValues[1]) }.size > 1) return null
        val direction = when {
            toOwner.containsMatchIn(text) -> Direction.INCOME
            credit != null && (debit == null || credit < debit) -> Direction.INCOME
            debit != null || payment.containsMatchIn(text) -> Direction.EXPENSE
            else -> return null
        }
        val party = party(heading, message, text, direction)
        if (party.isEmpty() && !account.containsMatchIn(text)) return null
        return KotakPayment(
            paise, direction, party,
            KotakParser.reference.find(text)?.groupValues?.get(1) ?: transactionId.find(text)?.groupValues?.get(1),
            ownSuffix(text, direction),
        )
    }

    /** Worth keeping so the parser can be improved: it names an amount, and holds no one-time password. */
    fun mentionsMoney(title: String, body: String): Boolean =
        join(title, body).let { money.containsMatchIn(it) && !otp.containsMatchIn(it) }

    private fun party(heading: String, message: String, text: String, direction: Direction): String {
        val income = direction == Direction.INCOME
        if (income) {
            for (part in listOf(message, heading)) payer.find(part)?.groupValues?.get(1)?.let(::name)?.let { return it }
            if (paidYou.containsMatchIn(message)) name(heading)?.let { return it }
        }
        return (if (income) from else payee).findAll(text).firstNotNullOfOrNull { name(it.groupValues[1]) }.orEmpty()
    }

    private fun name(value: String): String? =
        value.trim(' ', ':', ',', '-', '.').takeIf { it.isNotEmpty() && it.length <= 80 && !notAName.containsMatchIn(it) }

    /** The other side's account can be in the text too, and must not be taken for the owner's. */
    private fun ownSuffix(text: String, direction: Direction): String? {
        val other = if (direction == Direction.INCOME) "from" else "to"
        return KotakParser.accountSuffix.findAll(text)
            .filter { !text.substring(0, it.range.first).trimEnd().endsWith(" $other", ignoreCase = true) }
            .map { it.groupValues[1] }.distinct().singleOrNull()
    }

    private fun isBalance(text: String, start: Int): Boolean =
        Regex("""\bbal(?:ance)?\b[^.]{0,12}$""", RegexOption.IGNORE_CASE).containsMatchIn(text.substring(0, start))

    private fun tidy(value: String): String = value.trim().replace(Regex("""\s+"""), " ")

    private fun join(title: String, body: String): String = when {
        title.isEmpty() || body.startsWith(title, ignoreCase = true) -> body
        body.isEmpty() -> title
        else -> title.trimEnd('.', '!', ':') + ". " + body
    }
}
