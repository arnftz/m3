package dev.m3.tracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

private const val SHOWN_DAYS = 7L

/** What a payment is recognised by when it comes round again. Blank means it cannot repeat. */
internal fun repeatKey(details: EntryDetails): String = counterpartyKey(details.party.ifBlank { details.note })

/** Counted from the anchor each time, so a rule on the 31st returns to the 31st after February. */
internal fun RecurringRule.due(n: Long): LocalDate = when (every) {
    Every.WEEK -> anchor.plusWeeks(n)
    Every.MONTH -> anchor.plusMonths(n)
    Every.YEAR -> anchor.plusYears(n)
}

/** How many days early a payment still counts for the coming due date. */
private val Every.lead: Long get() = if (this == Every.WEEK) 3 else 10

private val Every.days: Double get() = when (this) {
    Every.WEEK -> 7.0
    Every.MONTH -> 30.44
    Every.YEAR -> 365.25
}

private val Every.word: String get() = when (this) {
    Every.WEEK -> "weekly"
    Every.MONTH -> "monthly"
    Every.YEAR -> "yearly"
}

internal data class Due(val rule: RecurringRule, val date: LocalDate, val paid: Transaction?)

/** The period containing [today], and the payment that settled it, if any. Null for a stopped rule. */
internal fun current(rule: RecurringRule, transactions: List<Transaction>, today: LocalDate): Due? {
    if (!rule.active) return null
    var n = 0L
    while (rule.due(n + 1).minusDays(rule.every.lead) <= today) n++
    return Due(rule, rule.due(n), paymentFor(rule, transactions, n))
}

/** The payment that settled period [n], counting one made a few days early. */
private fun paymentFor(rule: RecurringRule, transactions: List<Transaction>, n: Long): Transaction? {
    val start = rule.due(n).minusDays(rule.every.lead)
    val end = rule.due(n + 1).minusDays(rule.every.lead)
    return transactions.filter {
        it.details.direction != Direction.INCOME && repeatKey(it.details) == rule.party &&
            localDate(it.details.time).let { date -> date >= start && date < end }
    }.maxByOrNull { it.details.time }
}

/**
 * What is yet to leave before the month ends. [paise] comes out of the money available, on the days in [dates];
 * [onCard] is billed to a card and does not.
 */
internal data class StillDue(val paise: Long, val count: Int, val onCard: Long, val dates: List<Pair<LocalDate, Long>>)

/**
 * Unpaid bills up to the end of this month, late ones dated today, and expenses already entered with a later date,
 * which today's balance does not include yet.
 */
internal fun stillDue(snapshot: LedgerSnapshot, today: LocalDate): StillDue {
    val end = YearMonth.from(today).atEndOfMonth()
    val transactions = snapshot.transactions
    val cards = snapshot.accounts.filter { it.type == AccountType.CARD }.map { it.id }.toSet()
    val dates = mutableListOf<Pair<LocalDate, Long>>()
    var onCard = 0L
    for (rule in snapshot.recurring) {
        val due = current(rule, transactions, today) ?: continue
        val byCard = transactions.filter {
            it.details.direction != Direction.INCOME && repeatKey(it.details) == rule.party
        }.maxByOrNull { it.details.time }?.details?.accountId in cards
        var n = 0L
        while (rule.due(n) < due.date) n++
        var date = due.date
        while (date <= end) {
            if (paymentFor(rule, transactions, n) == null) {
                if (byCard) onCard += rule.paise else dates += maxOf(date, today) to rule.paise
            }
            date = rule.due(++n)
        }
    }
    val counted = available(snapshot, today).counted.map { it.id }.toSet()
    for (entry in transactions) {
        val date = localDate(entry.details.time)
        if (entry.details.direction == Direction.EXPENSE && entry.details.accountId in counted && date > today &&
            date <= end
        ) dates += date to entry.details.paise
    }
    dates.sortBy { it.first }
    return StillDue(dates.sumOf { it.second }, dates.size, onCard, dates)
}

/** Unpaid and either late or due within a week, soonest first. */
internal fun comingUp(rules: List<RecurringRule>, transactions: List<Transaction>, today: LocalDate): List<Due> =
    rules.mapNotNull { current(it, transactions, today) }
        .filter { it.paid == null && it.date <= today.plusDays(SHOWN_DAYS) }
        .sortedBy { it.date }

internal data class RepeatSuggestion(
    val party: String,
    val title: String,
    val paise: Long,
    val every: Every,
    val anchor: LocalDate,
)

private val rhythms = mapOf(Every.WEEK to 6L..8L, Every.MONTH to 26L..35L, Every.YEAR to 350L..380L)

/**
 * Payees paid at a steady gap for about the same amount, judged on their last four payments. A payee with any rule,
 * running or stopped, is left alone: stopping is also how a suggestion is turned down.
 */
internal fun suggestRepeats(transactions: List<Transaction>, rules: List<RecurringRule>, today: LocalDate): List<RepeatSuggestion> {
    val ruled = rules.map { it.party }.toSet()
    return transactions.filter { it.details.direction != Direction.INCOME }
        .groupBy { repeatKey(it.details) }
        .filterKeys { it.isNotEmpty() && it !in ruled }
        .mapNotNull { (party, entries) ->
            // The parts of a split payment are one payment.
            val payments = entries.groupBy { it.splitOf ?: it.id }.values
                .map { parts -> parts.first().details to parts.sumOf { it.details.paise } }
                .sortedBy { it.first.time }.takeLast(4)
            if (payments.size < 3) return@mapNotNull null
            val dates = payments.map { localDate(it.first.time) }
            val gaps = dates.zipWithNext(ChronoUnit.DAYS::between)
            val every = rhythms.entries.firstOrNull { (_, range) -> gaps.all { it in range } }?.key ?: return@mapNotNull null
            val amounts = payments.map { it.second }.sorted()
            val median = (amounts[(amounts.size - 1) / 2] + amounts[amounts.size / 2]) / 2
            if (amounts.any { abs(it - median) * 5 > median }) return@mapNotNull null
            if (ChronoUnit.DAYS.between(dates.last(), today) > every.days * 1.5) return@mapNotNull null
            val latest = payments.last()
            RepeatSuggestion(party, latest.first.title, latest.second, every, dates.last())
        }
        .sortedByDescending { it.anchor }.take(3)
}

/** What the running rules come to in an average month. */
internal fun monthlyTotal(rules: List<RecurringRule>): Long {
    val year = rules.filter { it.active }.sumOf {
        it.paise * when (it.every) { Every.WEEK -> 52; Every.MONTH -> 12; Every.YEAR -> 1 }
    }
    return (year + 6) / 12
}

internal fun dueLabel(date: LocalDate, today: LocalDate): String {
    val days = ChronoUnit.DAYS.between(today, date)
    return when {
        days == 0L -> "Due today"
        days == 1L -> "Due tomorrow"
        days == -1L -> "1 day late"
        days < 0 -> "${-days} days late"
        else -> "Due " + date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
    }
}

/** The label of the button in a payment's details, or null when the payment cannot repeat. */
internal fun repeatsLabel(entry: Transaction, rules: List<RecurringRule>): String? {
    val key = repeatKey(entry.details)
    if (entry.details.direction == Direction.INCOME || key.isEmpty()) return null
    val rule = rules.firstOrNull { it.active && it.party == key } ?: return "Repeats"
    return "Repeats ${rule.every.word}"
}

/** Home's part: what is due, and at most one suggestion. Draws nothing when there is neither. */
@Composable
internal fun ComingUp(
    snapshot: LedgerSnapshot,
    today: LocalDate,
    onOpen: () -> Unit,
    onRemind: (RepeatSuggestion) -> Unit,
    onDecline: (RepeatSuggestion) -> Unit,
    /** Off while something more important already asks for attention. */
    suggest: Boolean = true,
) {
    val due = remember(snapshot, today) { comingUp(snapshot.recurring, snapshot.transactions, today).take(3) }
    val suggestion = remember(snapshot, today) {
        suggestRepeats(snapshot.transactions, snapshot.recurring, today).firstOrNull()
    }
    if (due.isNotEmpty()) Column(Modifier.padding(top = 16.dp)) {
        Text("Coming up", style = MaterialTheme.typography.titleSmall)
        for (item in due) RuleRow(item.rule, dueLabel(item.date, today), onOpen)
    }
    if (suggest && suggestion != null) Column(Modifier.padding(top = 16.dp)) {
        ActionStrip("${suggestion.title} looks ${suggestion.every.word}", "Remind me", { onRemind(suggestion) },
            detail = inr(suggestion.paise))
        TextButton(onClick = { onDecline(suggestion) }, Modifier.align(Alignment.End)) { Text("No") }
    }
}

/** Keeps the list reachable while nothing is due. */
@Composable
internal fun RepeatingLink(snapshot: LedgerSnapshot, today: LocalDate, onOpen: () -> Unit) {
    val show = remember(snapshot, today) {
        snapshot.recurring.any { it.active } && comingUp(snapshot.recurring, snapshot.transactions, today).isEmpty()
    }
    if (show) TextButton(onClick = onOpen, Modifier.fillMaxWidth()) { Text("Repeating payments") }
}

@Composable
private fun RuleRow(rule: RecurringRule, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(rule.title, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Text(inr(rule.paise), style = MaterialTheme.typography.titleMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatEditor(
    key: String, title: String, paise: Long, every: Every, running: Boolean,
    onDismiss: () -> Unit, onSave: (String, Long, Every) -> Unit, onStop: () -> Unit,
) {
    var name by rememberSaveable(key) { mutableStateOf(title) }
    var amount by rememberSaveable(key) { mutableStateOf(BigDecimal.valueOf(paise, 2).toPlainString()) }
    var chosen by rememberSaveable(key) { mutableStateOf(every) }
    LedgerSheet("Repeating payment", onDismiss) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in Every.entries) FilterChip(selected = chosen == option, onClick = { chosen = option },
                label = { Text(option.word.replaceFirstChar(Char::uppercase)) })
        }
        LedgerField("Name", name, { name = it })
        LedgerField("Usual amount (₹)", amount, { amount = it }, keyboard = KeyboardType.Decimal)
        val value = parsePaise(amount)
        AccentButton("Save", { if (value != null) onSave(name.trim(), value, chosen) }, Modifier.fillMaxWidth(),
            value != null && name.isNotBlank())
        if (running) TextButton(onClick = onStop) { Text("Stop repeating") }
    }
}

/** Opened from a payment's details. */
@Composable
internal fun RepeatPaymentSheet(
    entry: Transaction,
    rules: List<RecurringRule>,
    onDismiss: () -> Unit,
    onSave: (id: Long?, party: String, title: String, paise: Long, every: Every, anchor: LocalDate) -> Unit,
    onStop: (Long) -> Unit,
) {
    val party = repeatKey(entry.details)
    val rule = rules.firstOrNull { it.active && it.party == party }
    RepeatEditor(
        "entry ${entry.id}", rule?.title ?: entry.details.title, rule?.paise ?: entry.details.paise,
        rule?.every ?: Every.MONTH, rule != null, onDismiss,
        onSave = { title, paise, every ->
            // A running rule keeps its day when only its name or amount changes.
            val anchor = rule?.takeIf { it.every == every }?.anchor ?: localDate(entry.details.time)
            onSave(rule?.id, party, title, paise, every, anchor)
        },
        onStop = { rule?.let { onStop(it.id) } },
    )
}

/** Every running rule, each open to editing or stopping. */
@Composable
internal fun RecurringSheet(
    snapshot: LedgerSnapshot,
    today: LocalDate,
    onDismiss: () -> Unit,
    onSave: (id: Long?, party: String, title: String, paise: Long, every: Every, anchor: LocalDate) -> Unit,
    onStop: (Long) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    val rules = snapshot.recurring.filter { it.active }
    val rule = rules.firstOrNull { it.id == editing }
    if (rule != null) {
        RepeatEditor(
            "rule ${rule.id}", rule.title, rule.paise, rule.every, true, onDismiss = { editing = null },
            onSave = { title, paise, every ->
                onSave(rule.id, rule.party, title, paise, every, rule.anchor)
                editing = null
            },
            onStop = { onStop(rule.id); editing = null },
        )
    } else LedgerSheet("Repeating payments", onDismiss) {
        if (rules.isEmpty()) EmptyNote("Nothing repeats. Open a payment and tap Repeats to add one.")
        else Text("${inr(monthlyTotal(rules))} a month", style = MaterialTheme.typography.titleLarge)
        val dues = rules.mapNotNull { current(it, snapshot.transactions, today) }.sortedBy { it.date }
        for (item in dues) {
            val state = if (item.paid != null) "Paid" else dueLabel(item.date, today)
            RuleRow(item.rule, "${item.rule.every.word.replaceFirstChar(Char::uppercase)}, ${state.replaceFirstChar(Char::lowercase)}") {
                editing = item.rule.id
            }
        }
    }
}
