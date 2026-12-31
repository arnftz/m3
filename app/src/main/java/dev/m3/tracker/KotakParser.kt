package dev.m3.tracker

import java.math.BigDecimal
import java.util.Locale

enum class Direction(val label: String) {
    EXPENSE("Expense"),
    INCOME("Income"),
    TRANSFER("Transfer")
}

internal fun parsePaise(value: String): Long? {
    val normalized = value.replace(",", "").trim()
    if (!Regex("""\d+(?:\.\d{1,2})?""").matches(normalized)) return null
    return runCatching { BigDecimal(normalized).movePointRight(2).longValueExact() }
        .getOrNull()?.takeIf { it > 0 }
}

internal fun counterpartyKey(value: String): String =
    value.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")

internal data class KotakPayment(
    val amount: Long,
    val direction: Direction,
    val counterparty: String,
    val reference: String?,
    val accountSuffix: String?,
)

internal object KotakParser {
    private val sender = Regex("""(?:[A-Z]{2}-)?KOTAK[BD](?:-[A-Z])?""", RegexOption.IGNORE_CASE)
    private val upi = Regex("""\bUPI\b""", RegexOption.IGNORE_CASE)
    private val account = Regex("""\b(?:a/c|acct|account)\b""", RegexOption.IGNORE_CASE)
    private val accountSuffix = Regex(
        """\b(?:a/c|acct|account)\b\s*(?:no\.?\s*)?[X*•-]*\s*(\d{4})(?!\d)""",
        RegexOption.IGNORE_CASE,
    )
    private val rejected = Regex(
        """\b(?:otp|failed|declined|unsuccessful|collect request|payment request|mandate created)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val reference = Regex(
        """\b(?:upi\s+)?(?:ref(?:erence)?\.?\s*(?:txn\s+id|no\.?|id)?|utr|rrn)\s*[:#-]?\s*(\d{8,22})\b""",
        RegexOption.IGNORE_CASE,
    )
    private const val MONEY = """(?:Rs\.?|INR|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?!\d|\.\d)"""
    private val amount = Regex(MONEY, RegexOption.IGNORE_CASE)
    private val debit = Regex("""\b(?:debited|debit ho gaye|paid|sent)\b""", RegexOption.IGNORE_CASE)
    private val credit = Regex(
        """\b(?:credited|credit ho gaye|received|sent\s+to\s+your\s+a/c)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val kotakSend = Regex(
        """^Sent\s+$MONEY\s+From\s+Kotak Mahindra Bank\s+a/c\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ownAccount = Regex(
        """^(?:your\s+)?(?:kotak\s+(?:mahindra\s+)?bank\s+)?(?:a/c|account|acct)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val partyEnd =
        """(?=\s+(?:on\s+\d|via\b|using\b|ref\b|reference\b|utr\b|rrn\b|avl\b|available\b|not you\b|upi\b|to\s+(?:your\s+)?(?:a/c|account)\b)|[.;](?:\s|$)|$)"""

    fun parse(address: String, body: String): KotakPayment? {
        if (!sender.matches(address.trim())) return null
        val text = body.trim().replace(Regex("""\s+"""), " ")
        if (rejected.containsMatchIn(text) || !account.containsMatchIn(text)) return null
        val kotakSendMatch = kotakSend.find(text)
        if (!upi.containsMatchIn(text) && kotakSendMatch == null) return null

        val debitMatch = debit.find(text)
        val creditMatch = credit.find(text)
        val direction = when {
            creditMatch != null && (debitMatch == null || creditMatch.range.first <= debitMatch.range.first) ->
                Direction.INCOME
            debitMatch != null -> Direction.EXPENSE
            else -> return null
        }
        val amountMatch = amount.find(text) ?: return null
        val paise = parsePaise(amountMatch.groupValues[1]) ?: return null
        val partyPattern = if (direction == Direction.EXPENSE) """\b(?:to|towards)\s+(.+?)""" else """\bfrom\s+(.+?)"""
        val party = Regex(partyPattern + partyEnd, RegexOption.IGNORE_CASE)
            .findAll(text)
            .map { it.groupValues[1].trim(' ', ':', ',', '-') }
            .firstOrNull { it.isNotBlank() && !ownAccount.containsMatchIn(it) }
            ?: if (direction == Direction.EXPENSE) {
                Regex("""^\s*(.+?)\s+ko\s+UPI\b""", RegexOption.IGNORE_CASE)
                    .find(text.substring(amountMatch.range.last + 1))
                    ?.groupValues?.get(1)?.trim().orEmpty()
            } else {
                ""
            }
        val suffixes = accountSuffix.findAll(text).map { it.groupValues[1] }.distinct().toList()
        return KotakPayment(paise, direction, party, reference.find(text)?.groupValues?.get(1), suffixes.singleOrNull())
    }
}
