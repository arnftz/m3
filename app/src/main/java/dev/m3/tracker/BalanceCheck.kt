package dev.m3.tracker

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Accounts whose balance can be seen somewhere else, or counted. */
internal val checkable = setOf(AccountType.CASH, AccountType.BANK, AccountType.WALLET, AccountType.CARD)

/**
 * How much more M³ had than the bank showed, at the time of the check. It is worked out again every time, so a
 * missed payment added later with its earlier date clears it.
 */
internal fun BalanceCheck.difference(account: Account, transactions: List<Transaction>): BigDecimal =
    account.trackedBalance(transactions.filter { it.details.time <= time }) - BigDecimal.valueOf(paise, 2)

internal data class CheckResult(
    val check: BalanceCheck,
    /** Positive when M³ has more than the bank. */
    val difference: BigDecimal,
    /** When the two last agreed: an earlier check that matches, or else the start of the opening date. */
    val since: Long?,
    /** The only entry since then that would explain the difference by itself. */
    val suspect: Transaction?,
) {
    val matches: Boolean get() = difference.signum() == 0
}

/** The newest check of an account that still counts, compared with what M³ has now. */
internal fun latestCheck(account: Account, checks: List<BalanceCheck>, transactions: List<Transaction>): CheckResult? {
    if (account.openingPaise == null) return null
    // A check from before the opening balance says nothing about it.
    val own = checks.filter {
        it.accountId == account.id && (account.openingDate == null || localDate(it.time) >= account.openingDate)
    }.sortedWith(compareBy({ it.time }, { it.id }))
    val check = own.lastOrNull() ?: return null
    val difference = check.difference(account, transactions)
    val agreed = own.dropLast(1).lastOrNull { it.difference(account, transactions).signum() == 0 }?.time
    val opened = account.openingDate?.atStartOfDay(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
    val suspect = if (difference.signum() == 0) null else transactions.filter {
        val time = it.details.time
        time <= check.time && (if (agreed != null) time > agreed else opened == null || time >= opened) &&
            BigDecimal.valueOf(it.details.effectOn(account.id), 2).compareTo(difference) == 0
    }.singleOrNull()
    return CheckResult(check, difference, agreed ?: opened, suspect)
}

/** What an entry adds to an account's balance, in paise. */
internal fun EntryDetails.effectOn(accountId: Long): Long = when {
    this.accountId == accountId -> if (direction == Direction.INCOME) paise else -paise
    direction == Direction.TRANSFER && destinationId == accountId -> paise
    else -> 0
}

/** A typed balance in paise. Unlike a payment it can be zero or below. */
internal fun parseBalance(value: String): Long? {
    val normalized = value.replace(",", "").trim()
    if (!Regex("""-?\d+(?:\.\d{1,2})?""").matches(normalized)) return null
    return runCatching { BigDecimal(normalized).movePointRight(2).longValueExact() }.getOrNull()
}

/** A card shows what is owed, which M³ keeps as a negative balance. */
internal fun balanceFromTyped(type: AccountType, typed: String): Long? =
    parseBalance(typed)?.let { if (type == AccountType.CARD) -it else it }

internal fun differenceText(type: AccountType, difference: BigDecimal): String {
    if (difference.signum() == 0) return if (type == AccountType.CASH) "Matches what you counted" else "Matches your bank"
    val amount = formatInr(difference.abs())
    val more = difference.signum() > 0
    return when (type) {
        AccountType.CARD -> "You owe $amount ${if (more) "more" else "less"} than M³ shows"
        else -> "M³ has $amount ${if (more) "more" else "less"} than " +
            if (type == AccountType.CASH) "you counted" else "your bank"
    }
}

internal fun checkedAgo(time: Long, today: LocalDate): String =
    when (val days = ChronoUnit.DAYS.between(localDate(time), today)) {
        in Long.MIN_VALUE..0L -> "checked today"
        1L -> "checked yesterday"
        else -> "checked $days days ago"
    }

private fun shortDate(time: Long, today: LocalDate): String {
    val date = localDate(time)
    return date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "d MMM" else "d MMM yyyy", Locale.ENGLISH))
}

private fun suspectText(entry: EntryDetails, today: LocalDate): String {
    val what = when (entry.direction) {
        Direction.EXPENSE -> "to ${entry.party.ifBlank { entry.title }}"
        Direction.INCOME -> "from ${entry.party.ifBlank { entry.title }}"
        Direction.TRANSFER -> "moved"
    }
    return "${inr(entry.paise)} $what on ${shortDate(entry.time, today)} may be recorded twice, or may not have gone through."
}

/** [compared] is set once something was checked here, so that a match is shown too. */
@Composable
internal fun CheckBalanceSheet(
    account: Account,
    snapshot: LedgerSnapshot,
    today: LocalDate,
    compared: Boolean,
    onDismiss: () -> Unit,
    onCompare: (Long) -> Unit,
    onAddMissing: () -> Unit,
    onAdjust: (BalanceCheck) -> Unit,
    onOpen: (Transaction) -> Unit,
) {
    var typed by rememberSaveable(account.id, snapshot.checks.size) { mutableStateOf("") }
    val card = account.type == AccountType.CARD
    val cash = account.type == AccountType.CASH
    val paise = balanceFromTyped(account.type, typed)
    val result = latestCheck(account, snapshot.checks, snapshot.transactions)?.takeIf { compared || !it.matches }
    LedgerSheet("Check ${account.name}", onDismiss) {
        if (account.openingPaise == null) {
            Text(if (cash) "M³ has no balance for this account yet. Count your cash to set it."
                else "M³ has no balance for this account yet. What you type here sets it.")
        } else {
            val balance = account.trackedBalance(snapshot.transactions, today)
            Text(if (card) "M³ says you owe ${formatInr(balance.negate())}" else "M³ has ${formatInr(balance)}",
                style = MaterialTheme.typography.titleLarge)
        }
        if (result != null) {
            Text(differenceText(account.type, result.difference), style = MaterialTheme.typography.titleMedium,
                color = if (result.matches) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            Text(checkedAgo(result.check.time, today).replaceFirstChar(Char::uppercase),
                style = MaterialTheme.typography.bodySmall)
            if (!result.matches) {
                val missing = if (result.difference.signum() > 0) "a payment" else "money coming in"
                val since = result.since?.let { " since ${shortDate(it, today)}" }.orEmpty()
                Text("Probably $missing is missing$since.")
                result.suspect?.let {
                    Text(suspectText(it.details, today))
                    TextButton(onClick = { onOpen(it) }) { Text("Open it") }
                }
                AccentButton("Add the missing payment", onAddMissing, Modifier.fillMaxWidth())
                TextButton(onClick = { onAdjust(result.check) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Record as adjustment")
                }
            }
            HorizontalDivider()
        }
        LedgerField(
            when {
                card -> "What you owe (₹)"
                cash -> "Count your cash (₹)"
                else -> "What your bank shows (₹)"
            }, typed, { typed = it }, keyboard = KeyboardType.Decimal,
        )
        AccentButton("Compare", { paise?.let(onCompare) }, Modifier.fillMaxWidth(), paise != null)
    }
}
