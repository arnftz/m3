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
) {
    /** The owner's own account digits, from whichever alert gave them. */
    val suffix: String? get() = alerts.firstNotNullOfOrNull { it.suffix }
    val needsCategory: Boolean get() = details.direction != Direction.TRANSFER && details.category.name.isBlank()
    val needsAccount: Boolean get() = details.accountId == null && alerts.isNotEmpty()
    val needsReview: Boolean get() = needsCategory || needsAccount
}

internal data class LedgerSnapshot(
    val transactions: List<Transaction> = emptyList(),
    val accounts: List<Account> = emptyList(),
    val options: Map<Direction, List<Category>> = emptyMap(),
    /** Payees, by [counterpartyKey], whose payments are really money moved to a friend or savings account. */
    val payeeAccounts: Map<String, Long> = emptyMap(),
)

internal fun localDate(time: Long): LocalDate =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

internal fun distinctTags(tags: List<String>): List<String> =
    tags.map(String::trim).filter(String::isNotEmpty).distinctBy { it.lowercase(Locale.ROOT) }

internal fun Account.trackedBalance(transactions: List<Transaction>): BigDecimal {
    var balance = BigDecimal.valueOf(openingPaise ?: 0, 2)
    for ((_, entry) in transactions) {
        if (openingDate != null && localDate(entry.time) < openingDate) continue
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
            (primary.details.direction == Direction.TRANSFER || primary.details.direction != it.details.direction)
    }
