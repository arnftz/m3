package dev.m3.tracker

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal enum class AccountType(val label: String) {
    CASH("Cash"), BANK("Bank"), CARD("Card"), WALLET("Wallet"), SAVINGS("Savings"), DEBT("Debt")
}

internal data class Account(
    val id: Long,
    val name: String,
    val type: AccountType,
    val openingPaise: Long?,
    val openingDate: LocalDate?,
    val archived: Boolean,
    /** What the owner wants to have saved here, and by when. */
    val goalPaise: Long? = null,
    val goalDate: LocalDate? = null,
)

internal data class Category(val name: String = "", val subcategory: String = "") {
    val label: String get() = listOf(name, subcategory).filter(String::isNotBlank).joinToString(" / ")
}

internal data class EntryDetails(
    val paise: Long,
    val direction: Direction,
    val party: String,
    val category: Category,
    val time: Long,
    val accountId: Long? = null,
    val destinationId: Long? = null,
    val notes: String = "",
    val tags: List<String> = emptyList(),
    val note: String = "",
) {
    val title: String get() = note.ifBlank { party }.ifBlank { direction.label }
}

internal data class SmsSource(
    val key: String,
    val reference: String?,
    val suffix: String?,
    val direction: Direction,
    val time: Long,
    /** The amount in the alert. Null for alerts saved before it was kept. */
    val paise: Long? = null,
)

internal data class Receipt(val id: String, val name: String)

internal data class Transaction(
    val id: Long,
    val details: EntryDetails,
    val alerts: List<SmsSource>,
    val receipts: List<Receipt>,
    /** The first part of the split payment this entry belongs to. */
    val splitOf: Long? = null,
    /** The purchase this money came back for. See [applyRefunds]. */
    val refundOf: Long? = null,
    /** On an expense, how much of it came back. */
    val refunded: Long = 0,
    /** On a linked income, how much of it went to lowering the purchase. */
    val offset: Long = 0,
    /** The [Outing] it is shown under. Every part of a split payment follows the first. */
    val outing: Long? = null,
) {
    /** The owner's own account digits, from whichever alert gave them. */
    val suffix: String? get() = alerts.firstNotNullOfOrNull { it.suffix }
    /** What counts as spending. Balances use the real amount. */
    val spent: Long get() = if (details.direction == Direction.EXPENSE) details.paise - refunded else 0
    /** What counts as income. */
    val received: Long get() = if (details.direction == Direction.INCOME) details.paise - offset else 0
    val needsCategory: Boolean
        get() = details.direction != Direction.TRANSFER && refundOf == null && details.category.name.isBlank()
    val needsAccount: Boolean get() = details.accountId == null && alerts.isNotEmpty()
    val needsReview: Boolean get() = needsCategory || needsAccount
}

/** Payments shown as one, such as an evening out. It changes no amount, category or date. */
internal data class Outing(val id: Long, val name: String)

/** What the bank showed for an account at one moment. */
internal data class BalanceCheck(val id: Long, val accountId: Long, val time: Long, val paise: Long)

internal enum class Every { WEEK, MONTH, YEAR }

/** A payment that comes back. Due dates count from [anchor]. */
internal data class RecurringRule(
    val id: Long,
    val party: String,
    val title: String,
    val paise: Long,
    val every: Every,
    val anchor: LocalDate,
    val active: Boolean,
)

internal data class LedgerSnapshot(
    val transactions: List<Transaction> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val options: Map<Direction, List<Category>> = emptyMap(),
    /** Payees, by [counterpartyKey], whose payments are really money moved to a friend or savings account. */
    val payeeAccounts: Map<String, Long> = emptyMap(),
    val checks: List<BalanceCheck> = emptyList(),
    /** Monthly limits by top-level category; a blank name is all spending. */
    val budgets: Map<String, Long> = emptyMap(),
    val recurring: List<RecurringRule> = emptyList(),
    val outings: List<Outing> = emptyList(),
    /** False until the database has been read, so that an empty ledger is not mistaken for a new one. */
    val loaded: Boolean = false,
)

/**
 * Works out how much of each purchase came back. Only income linked to an expense counts, oldest first and never
 * beyond the purchase, so anything extra stays income. Other links are hidden.
 */
internal fun applyRefunds(entries: List<Transaction>): List<Transaction> {
    val purchases = entries.filter { it.details.direction == Direction.EXPENSE }.associateBy { it.id }
    val refunded = mutableMapOf<Long, Long>()
    val offsets = mutableMapOf<Long, Long>()
    val refunds = entries.filter { it.details.direction == Direction.INCOME && it.refundOf in purchases }
    for (refund in refunds.sortedWith(compareBy({ it.details.time }, { it.id }))) {
        val purchase = purchases.getValue(checkNotNull(refund.refundOf))
        val before = refunded[purchase.id] ?: 0
        val used = minOf(refund.details.paise, purchase.details.paise - before)
        offsets[refund.id] = used
        refunded[purchase.id] = before + used
    }
    return entries.map { entry ->
        entry.copy(refundOf = entry.refundOf.takeIf { entry.id in offsets }, refunded = refunded[entry.id] ?: 0,
            offset = offsets[entry.id] ?: 0)
    }
}

internal fun localDate(time: Long): LocalDate =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun distinctTags(tags: List<String>): List<String> =
    tags.map(String::trim).filter(String::isNotEmpty).distinctBy { it.lowercase(Locale.ROOT) }

/** [through] leaves out entries dated after that day; null counts them all. */
internal fun Account.trackedBalance(transactions: List<Transaction>, through: LocalDate? = null): BigDecimal {
    var balance = BigDecimal.valueOf(openingPaise ?: 0, 2)
    for ((_, entry) in transactions) {
        if (openingDate != null && localDate(entry.time) < openingDate) continue
        if (through != null && localDate(entry.time) > through) continue
        val amount = BigDecimal.valueOf(entry.paise, 2)
        if (entry.accountId == id) {
            balance = if (entry.direction == Direction.INCOME) balance + amount else balance - amount
        }
        if (entry.direction == Direction.TRANSFER && entry.destinationId == id) balance += amount
    }
    return balance
}

internal fun matchingAlerts(primary: Transaction, entries: List<Transaction>): List<Transaction> =
    entries.filter {
        it.id != primary.id && it.alerts.isNotEmpty() && it.details.direction != Direction.TRANSFER &&
            it.details.paise == primary.details.paise &&
            (primary.details.direction == Direction.TRANSFER || primary.details.direction != it.details.direction) &&
            // A split payment is already accounted for.
            !it.isSplit(entries)
    }
